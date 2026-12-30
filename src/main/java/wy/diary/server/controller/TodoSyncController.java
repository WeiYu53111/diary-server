package wy.diary.server.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import wy.diary.server.entity.TodoItem;
import wy.diary.server.mapper.DiaryMapper;
import wy.diary.server.model.ApiResponse;

import java.time.*;
import java.util.*;

@RestController
@RequestMapping("/api/todo")
public class TodoSyncController {
    private final JdbcTemplate db;
    private final DiaryMapper diaries;
    private final ObjectMapper json;

    public TodoSyncController(JdbcTemplate db, DiaryMapper diaries, ObjectMapper json) {
        this.db = db;
        this.diaries = diaries;
        this.json = json;
    }

    public record Change(String clientId, long seq, boolean deleted, TodoItem body) {}
    public record Write(long base, UUID operation, boolean deleted, TodoItem body) {}

    private static void check(boolean valid, HttpStatus status) {
        if (!valid) throw new ResponseStatusException(status);
    }

    private List<Change> rows(String owner, String where, Object arg) {
        return db.query("""
            SELECT id,client_id,sync_seq,deleted,title,description,category_label,tags_json,status,priority,
                planned_date,due_date,completed_at,db_create_time,db_update_time,source_type,source_diary_ids
            FROM todo_item WHERE open_id=? AND
            """ + where, (rs,i) -> {
            TodoItem item = new TodoItem();
            item.setId(rs.getLong("id"));
            boolean deleted = rs.getBoolean("deleted") || "CANCELLED".equals(rs.getString("status"));
            if (!deleted) {
                item.setTitle(rs.getString("title"));
                item.setDescription(rs.getString("description"));
                item.setCategoryLabel(rs.getString("category_label"));
                item.setTagsJson(rs.getString("tags_json"));
                item.setStatus(TodoItem.Status.valueOf(Objects.toString(rs.getString("status"),"PENDING")));
                item.setPriority(TodoItem.Priority.valueOf(Objects.toString(rs.getString("priority"),"MEDIUM")));
                item.setPlannedDate(rs.getObject("planned_date",LocalDate.class));
                item.setDueDate(rs.getObject("due_date",LocalDate.class));
                item.setCompletedAt(rs.getObject("completed_at",LocalDateTime.class));
                item.setDbCreateTime(rs.getObject("db_create_time",LocalDateTime.class));
                item.setDbUpdateTime(rs.getObject("db_update_time",LocalDateTime.class));
                item.setSourceType(TodoItem.SourceType.valueOf(rs.getString("source_type")));
                item.setSourceDiaryIds(rs.getString("source_diary_ids"));
            }
            return new Change(rs.getString("client_id"),rs.getLong("sync_seq"),deleted,item);
        },owner,arg);
    }

    @GetMapping("/changes")
    @Transactional(readOnly=true)
    public Map<String,Object> changes(@RequestAttribute("openid") String owner,
            @RequestParam(defaultValue="0") long after,@RequestParam(defaultValue="") String epoch) {
        String current = db.queryForObject("SELECT epoch FROM todo_sync_clock WHERE singleton=1",String.class);
        var page = rows(owner,"sync_seq>? ORDER BY sync_seq LIMIT 51",epoch.equals(current)?Math.max(after,0):0);
        return ApiResponse.success(Map.of("epoch",current,"more",page.size()>50,
                "changes",page.subList(0,Math.min(50,page.size()))));
    }

    @GetMapping("/sync/{clientId}")
    public Map<String,Object> current(@RequestAttribute("openid") String owner, @PathVariable UUID clientId) {
        var matches = rows(owner, "client_id=?", clientId.toString());
        check(!matches.isEmpty(), HttpStatus.NOT_FOUND);
        return ApiResponse.success(matches.get(0));
    }

    @PutMapping("/sync/{clientId}")
    @Transactional
    public Map<String,Object> save(@RequestAttribute("openid") String owner,@PathVariable UUID clientId,
                                    @RequestBody Write write) throws Exception {
        check(write.operation()!=null && write.base()>=0,HttpStatus.BAD_REQUEST);
        String id=clientId.toString(), operation=write.operation().toString();
        var previous=db.queryForList("""
            SELECT sync_seq, sync_operation, deleted+0 AS removed FROM todo_item
            WHERE open_id=? AND client_id=? FOR UPDATE
            """,owner,id);
        if (!previous.isEmpty()) {
            var row=previous.get(0);
            if (operation.equals(row.get("sync_operation")))
                return ApiResponse.success(rows(owner,"client_id=?",id).get(0));
            check(((Number)row.get("removed")).intValue()==0 &&
                    ((Number)row.get("sync_seq")).longValue()==write.base(),HttpStatus.CONFLICT);
        } else check(write.base()==0 && !write.deleted(),HttpStatus.CONFLICT);

        if (write.deleted()) {
            db.update("UPDATE todo_item SET deleted=1,sync_operation=? WHERE open_id=? AND client_id=?",operation,owner,id);
        } else {
            TodoItem b=write.body();
            check(b!=null && b.getTitle()!=null && !b.getTitle().isBlank() && b.getTitle().length()<=255 &&
                    b.getPriority()!=null && b.getStatus()!=null && b.getStatus()!=TodoItem.Status.CANCELLED &&
                    (b.getCategoryLabel()==null || b.getCategoryLabel().length()<=50),HttpStatus.BAD_REQUEST);
            String tags=Objects.requireNonNullElse(b.getTagsJson(),"[]");
            try {
                var labels = json.readTree(tags);
                check(labels != null && labels.isArray(), HttpStatus.BAD_REQUEST);
                for (var label : labels) check(label.isTextual(), HttpStatus.BAD_REQUEST);
            } catch (JsonProcessingException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            LocalDateTime done=b.getStatus()==TodoItem.Status.COMPLETED ?
                    Objects.requireNonNullElseGet(b.getCompletedAt(),LocalDateTime::now) : null;
            try {
                if (previous.isEmpty()) {
                    String source=b.getSourceDiaryId();
                    String type="MANUAL";
                    if (source!=null) {
                        check(diaries.ownedDiary(owner,source)!=null,HttpStatus.UNPROCESSABLE_ENTITY);
                        type=b.getSourceType()==TodoItem.SourceType.AI?"AI":"DIARY";
                    } else check(b.getSourceType()!=TodoItem.SourceType.AI,HttpStatus.BAD_REQUEST);
                    db.update("""
                        INSERT INTO todo_item(open_id,client_id,title,description,category,priority,status,planned_date,
                            due_date,category_label,tags_json,completed_at,created_date,source_type,source_diary_ids,sync_operation)
                        VALUES(?,?,?,?,'PROJECT',?,?,?,?,?,?,?,?,?,?,?)
                        """,owner,id,b.getTitle().trim(),b.getDescription(),b.getPriority().name(),b.getStatus().name(),
                            b.getPlannedDate(),b.getDueDate(),b.getCategoryLabel(),tags,done,LocalDate.now(),type,
                            source==null?null:json.writeValueAsString(List.of(source)),operation);
                } else {
                    db.update("""
                        UPDATE todo_item SET title=?,description=?,priority=?,status=?,planned_date=?,due_date=?,
                          category_label=?,tags_json=?,completed_at=?,sync_operation=? WHERE open_id=? AND client_id=?
                        """,b.getTitle().trim(),b.getDescription(),b.getPriority().name(),b.getStatus().name(),
                            b.getPlannedDate(),b.getDueDate(),b.getCategoryLabel(),tags,done,operation,owner,id);
                }
            } catch (DuplicateKeyException e) { throw new ResponseStatusException(HttpStatus.CONFLICT); }
        }
        return ApiResponse.success(rows(owner,"client_id=?",id).get(0));
    }
}
