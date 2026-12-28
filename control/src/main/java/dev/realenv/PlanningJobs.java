package dev.realenv;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.*;
import org.slf4j.LoggerFactory;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1")
class PlanningJobs {
    private final Store s;
    private final Plans plans;
    private final TransactionTemplate tx;
    private final RestClient planner;

    PlanningJobs(Store s, Plans plans, TransactionTemplate tx, @Value("${planner.url}") String url,
                 @Value("${service.token}") String token) {
        this.s=s;
        this.tx=tx;
        this.plans=plans;
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(15000);
        this.planner=RestClient.builder().baseUrl(url).requestFactory(factory)
            .defaultHeader("Authorization","Bearer "+token).build();
    }

    record Request(String versionId, String strategy, Boolean useKnowledge) {}

    @PostMapping("/projects/{project}/plans")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    Object enqueue(@PathVariable String project, @RequestHeader("Idempotency-Key") String key,
                   @RequestBody Request request) {
        if (key.isBlank() || key.length()>64 || !"A".equals(request.strategy)
                || !Boolean.FALSE.equals(request.useKnowledge))
            throw Fault.bad("首版仅支持 A 组规则规划且不启用经验检索，请提供有效幂等键");
        s.lockProject(project);
        String config=s.json(request), digest=s.digest(config);
        var existing=s.db.queryForList("select digest,response from idempotency where project_id=? and actor_id='local' and operation_key='plan' and request_key=?",project,key);
        if (!existing.isEmpty()) {
            var row=existing.get(0);
            if (!digest.equals(row.get("digest"))) throw Fault.conflict("幂等键已被不同请求使用");
            return s.read(row.get("response"));
        }
        s.one("select id from source_version where project_id=? and id=? and status='READY'", project,request.versionId);
        String id=s.id();
        var ack=Map.of("jobId",id,"status","QUEUED");
        s.db.update("insert into job(id,version_id,config,status,updated_at) values(?,?,?,'QUEUED',current_timestamp)",
            id,request.versionId,config);
        s.db.update("insert into idempotency(id,project_id,actor_id,operation_key,request_key,digest,resource_id,response,expires_at) values(?,?,'local','plan',?,?,?,?,?)",
            s.id(),project,key,digest,id,s.json(ack),Timestamp.from(Instant.now().plus(Duration.ofDays(7))));
        return ack;
    }

    @GetMapping("/jobs/{id}")
    Object status(@PathVariable String id) {
        var row=s.one("select j.status,j.error_code,p.id from job j left join plan_version p on p.job_id=j.id where j.id=?",id);
        var result=new HashMap<String,Object>();
        result.put("jobId",id);
        result.put("status",row.get("status"));
        if(row.get("error_code")!=null) result.put("errorCode",row.get("error_code"));
        if(row.get("id")!=null) result.put("planId",row.get("id"));
        return result;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        // Single worker only. A completed draft and its job status commit together.
        s.db.update("update job set status='QUEUED' where status='RUNNING'");
    }

    @Scheduled(fixedDelay=600,initialDelay=1500)
    public void poll() {
        var queue=s.db.queryForList("""
            select j.id,j.version_id,j.config,v.project_id from job j
            join source_version v on j.version_id=v.id
            where j.status='QUEUED' order by j.created_at limit 1
            """);
        if(queue.isEmpty()) return;
        var row=queue.get(0);
        String id=(String)row.get("id"), version=(String)row.get("version_id");
        if(s.db.update("update job set status='RUNNING',updated_at=current_timestamp where id=? and status='QUEUED'",id)==0) return;
        try {
            var units=s.db.query("select * from source_unit where version_id=? order by kind,id",
                (r,index)->Map.of("id",r.getString("id"),"kind",r.getString("kind"),
                    "content",r.getString("content"),"path",s.read(r.getString("locator")).path("path").asText()),version);
            var work=Map.of("jobId",id,"versionId",version,"units",units,"config",s.read(row.get("config")));
            JsonNode draft=planner.post().uri("/internal/v1/plan-drafts").body(work).retrieve().body(JsonNode.class);
            if(draft==null || !id.equals(draft.path("jobId").asText()) ||
                !version.equals(draft.path("versionId").asText()) || !draft.path("cases").isArray() || draft.get("cases").isEmpty())
                throw Fault.bad("规划返回无效");
            tx.executeWithoutResult(t->{
                plans.save((String)row.get("project_id"),version,id,draft.get("cases"));
                s.db.update("update job set status='SUCCEEDED',updated_at=current_timestamp where id=?",id);
            });
        } catch(Exception e) {
            String code = e instanceof ResourceAccessException ? "PLANNER_OFFLINE" : "PLANNING_FAILED";
            if(e instanceof HttpClientErrorException http && http.getStatusCode().value()==422)
                code="CHECK_CRITERIA";
            LoggerFactory.getLogger(getClass()).warn("Job {} failed: {}",id,e.getClass().getSimpleName());
            s.db.update("update job set status='FAILED',error_code=?,updated_at=current_timestamp where id=?",code,id);
        }
    }
}
