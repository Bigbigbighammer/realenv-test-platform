package dev.realenv;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/v1/plans")
class Plans {
    private final Store s;
    Plans(Store s) { this.s=s; }

    void save(String project, String version, String job, JsonNode cases) {
        s.lockProject(project);
        String plan=s.id();
        Integer next=s.db.queryForObject("select coalesce(max(version),0)+1 from plan_version where project_id=?",Integer.class,project);
        s.db.update("insert into plan_version(id,project_id,job_id,version,revision,status) values(?,?,?,?,1,'DRAFT')",
            plan,project,job,next);
        for(JsonNode item:cases) {
            String source=item.path("sourceId").asText(),code=item.path("code").asText();
            String text=(String)s.one("select content from source_unit where id=? and version_id=? and kind='PRD'",source,version).get("content");
            String expected=item.path("expected").asText(), action=item.path("action").asText();
            String issue=item.path("issue").asText();
            boolean valid=issue.isBlank();
            if (!code.matches("AC-[0-9]{1,10}") || !text.contains(code) ||
                (valid && (action.isBlank() || expected.isBlank() || !text.contains(expected) || item.path("routes").isEmpty())))
                throw Fault.bad("原文依据不完整");
            var found=s.db.queryForList("select id from criterion where unit_id=? and code=?",String.class,source,code);
            String criterion=found.isEmpty()?s.id():found.get(0);
            if(found.isEmpty()) s.db.update("insert into criterion(id,unit_id,code,rule_text,expected) values(?,?,?,?,?)",
                criterion,source,code,item.path("title").asText(),s.json(expected));
            String cid=s.id(), step=s.id();
            s.db.update("insert into test_case(id,plan_id,code,role,risk,fixture,preconditions,status) values(?,?,?,?,?,?,'[]',?)",
                cid,plan,code,item.path("role").asText(),item.path("risk").asText(),s.json(item),valid?"READY":"PENDING");
            s.db.update("insert into criterion_case(id,criterion_id,case_id,valid) values(?,?,?,?)",s.id(),criterion,cid,valid);
            s.db.update("insert into case_step(id,case_id,step_no,action,params,deps) values(?,?,1,'manual.review',?,'[]')",
                step,cid,s.json(Map.of("action",action,"routes",item.path("routes"))));
            s.db.update("insert into assertion(id,step_id,source_id,metric,operator,expected,required_steps,enabled) values(?,?,?,'business','matches',?,'[1]',?)",
                s.id(),step,source,s.json(expected),valid);
            if(!valid) s.db.update("insert into review_issue(id,version_id,left_id,kind,affected,status) values(?,?,?,?,?,'OPEN')",
                cid,version,source,issue,s.json(List.of(cid)));
        }
    }

    @GetMapping("/{id}")
    @Transactional(readOnly=true)
    public Object detail(@PathVariable String id) {
        var plan=s.one("select id,revision,status from plan_version where id=?",id);
        var cases=new ArrayList<Object>();
        var matrix=new ArrayList<Object>();
        var issues=new ArrayList<Object>();
        for(var row:s.db.queryForList("""
            select c.id,c.fixture,c.status,r.decision from test_case c
            left join review_issue r on r.id=c.id where c.plan_id=? order by c.code
            """,id)) {
            var item=(ObjectNode)s.read(row.get("fixture"));
            String cid=(String)row.get("id"), state=(String)row.get("status");
            item.put("id",cid).put("status",state);
            cases.add(item);
            matrix.add(Map.of("criterion",item.path("code").asText(),"caseId",cid,"covered","READY".equals(state)));
            if(!"READY".equals(state)) issues.add(Map.of("id",cid,"status",state,"reason",
                Objects.toString(row.get("decision"),item.path("issue").asText())));
        }
        return Map.of("id",id,"revision",plan.get("revision"),"status",plan.get("status"),
            "cases",cases,"matrix",matrix,"issues",issues);
    }

    private void editable(String id, JsonNode request) {
        var row=s.one("select status,revision from plan_version where id=? for update",id);
        if(!"DRAFT".equals(row.get("status")) ||
            ((Number)row.get("revision")).intValue()!=request.path("revision").asInt(-1))
            throw Fault.conflict("计划已更新或冻结，请刷新");
    }

    @PostMapping("/{id}/issues/{issueId}/resolve")
    @Transactional
    public Object defer(@PathVariable String id, @PathVariable String issueId, @RequestBody JsonNode body) {
        editable(id,body);
        String reason=body.path("reason").asText("").strip();
        if(!"DEFER".equals(body.path("decision").asText()) || reason.isEmpty() || reason.length()>500)
            throw Fault.bad("当前仅支持填写理由后暂缓，确认请修订原文再生成");
        if(s.db.update("update test_case set status='DEFERRED' where id=? and plan_id=? and status='PENDING'",issueId,id)!=1)
            throw Fault.conflict("当前问题不可重复处理");
        s.db.update("update review_issue set status='DEFERRED',decision=?,reviewer_id='local' where id=?",reason,issueId);
        s.db.update("update plan_version set revision=revision+1 where id=?",id);
        return detail(id);
    }

    @PostMapping("/{id}/publish")
    @Transactional
    public Object publish(@PathVariable String id,@RequestBody JsonNode body) {
        String project=(String)s.one("select project_id from plan_version where id=?",id).get("project_id");
        s.lockProject(project);
        editable(id,body);
        var states=s.db.queryForList("select status from test_case where plan_id=?",String.class,id);
        if(states.contains("PENDING") || !states.contains("READY"))
            throw Fault.conflict("必须有有效用例，并处理全部待确认项");
        s.db.update("update plan_version set status='ARCHIVED',active_key=null where active_key=?",project);
        s.db.update("update plan_version set status='ACTIVE',active_key=?,published_at=current_timestamp,revision=revision+1 where id=?",project,id);
        return detail(id);
    }
}
