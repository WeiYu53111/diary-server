package wy.diary.server.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;
import wy.diary.server.dao.TodoItemDao;
import wy.diary.server.entity.TodoItem;
import wy.diary.server.model.ApiResponse;
import wy.diary.server.mapper.AgendaQuery;
import wy.diary.server.mapper.TodoItemMapper;
import wy.diary.server.mapper.DiaryMapper;
import org.springframework.dao.DuplicateKeyException;
import java.time.LocalDateTime;
import java.util.Set;
import org.json.JSONArray;
import wy.diary.server.service.TodoAnalysisService;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 待做事项控制器
 */
@RestController
@RequestMapping("/api/todo")
@CrossOrigin
public class TodoController {

    private static final Logger logger = LoggerFactory.getLogger(TodoController.class);

    @Autowired
    private TodoItemDao todoItemDao;

    @Autowired
    private TodoAnalysisService todoAnalysisService;

    @Autowired
    private TodoItemMapper mapper;

    @Autowired
    private DiaryMapper diaries;

    @GetMapping("/page")
    public Map<String, Object> page(
            @RequestAttribute("openid") String owner,
            @RequestParam(defaultValue="TODAY") String view,
            @RequestParam(defaultValue="0") int pageIndex,
            @RequestParam(defaultValue="30") int pageSize,
            @RequestParam(defaultValue="") String query,
            @RequestParam(defaultValue="false") boolean important,
            @RequestParam(required=false) LocalDate start,
            @RequestParam(required=false) LocalDate end,
            @RequestParam(required=false) TodoItem.Status status) {
        if (!Set.of("TODAY", "FUTURE", "ALL", "DONE").contains(view) || pageIndex < 0 ||
                pageSize < 1 || pageSize > 100 || (long) pageIndex * pageSize > Integer.MAX_VALUE ||
                (start != null && end != null && start.isAfter(end))) {
            return ApiResponse.error("日期范围、视图或页码无效");
        }
        var filter = new AgendaQuery(owner, view, LocalDate.now(), query.trim(), important, start, end,
                status == null ? null : status.name(), pageIndex * pageSize, pageSize);
        long count = mapper.agendaCount(filter);
        return ApiResponse.success(Map.of("records", mapper.agenda(filter), "totalCount", count,
                "hasNext", (long) filter.offset() + pageSize < count, "today", filter.today(),
                "progress", mapper.todayCounts(filter)));
    }

    @PutMapping("/schedule")
    public Map<String, Object> schedule(@RequestAttribute("openid") String owner,
            @RequestParam Long id, @RequestParam LocalDate plannedDate) {
        return mapper.reschedule(owner, id, plannedDate) > 0
                ? ApiResponse.success(true) : ApiResponse.error("待办不存在或已完成");
    }

    /**
     * 根据用户OpenID查询待做事项列表
     */
    @GetMapping("/list")
    public Map<String, Object> getTodoList(@RequestAttribute("openid") String openId) {
        try {
            List<TodoItem> todoItems = todoItemDao.selectByOpenId(openId);
            return ApiResponse.success(todoItems);
        } catch (Exception e) {
            logger.error("查询待做事项列表失败", e);
            return ApiResponse.error("查询失败");
        }
    }

    /**
     * 根据类别查询待做事项列表
     */
    @GetMapping("/list/category")
    public Map<String, Object> getTodoListByCategory(
            @RequestAttribute("openid") String openId,
            @RequestParam TodoItem.Category category) {
        try {
            List<TodoItem> todoItems = todoItemDao.selectByOpenIdAndCategory(openId, category);
            return ApiResponse.success(todoItems);
        } catch (Exception e) {
            logger.error("根据类别查询待做事项失败", e);
            return ApiResponse.error("查询失败");
        }
    }

    /**
     * 根据状态查询待做事项列表
     */
    @GetMapping("/list/status")
    public Map<String, Object> getTodoListByStatus(
            @RequestAttribute("openid") String openId,
            @RequestParam TodoItem.Status status) {
        try {
            List<TodoItem> todoItems = todoItemDao.selectByOpenIdAndStatus(openId, status);
            return ApiResponse.success(todoItems);
        } catch (Exception e) {
            logger.error("根据状态查询待做事项失败", e);
            return ApiResponse.error("查询失败");
        }
    }

    /**
     * 根据日期范围查询待做事项列表
     */
    @GetMapping("/list/dateRange")
    public Map<String, Object> getTodoListByDateRange(
            @RequestAttribute("openid") String openId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        try {
            List<TodoItem> todoItems = todoItemDao.selectByOpenIdAndDateRange(openId, startDate, endDate);
            return ApiResponse.success(todoItems);
        } catch (Exception e) {
            logger.error("根据日期范围查询待做事项失败", e);
            return ApiResponse.error("查询失败");
        }
    }

    /**
     * 根据ID查询待做事项详情
     */
    @GetMapping("/{id}")
    public Map<String, Object> getTodoDetail(@PathVariable Long id, @RequestAttribute("openid") String openId) {
        try {
            TodoItem todoItem = todoItemDao.selectById(openId, id);
            if (todoItem == null) {
                return ApiResponse.error("待做事项不存在");
            }
            return ApiResponse.success(todoItem);
        } catch (Exception e) {
            logger.error("查询待做事项详情失败", e);
            return ApiResponse.error("查询失败");
        }
    }

    /**
     * 创建待做事项
     */
    @PostMapping("/create")
    public Map<String, Object> createTodo(@RequestBody TodoItem todoItem, @RequestAttribute("openid") String openId) {
        todoItem.setOpenId(openId);
        try {
            if (todoItem.getTitle() == null || todoItem.getTitle().isBlank()) {
                return ApiResponse.error("标题不能为空");
            }
            todoItem.setId(null);
            todoItem.setTitle(todoItem.getTitle().trim());
            if (todoItem.getTitle().length() > 255) return ApiResponse.error("标题过长");
            todoItem.setSourceDiaryIds(null);
            String source = todoItem.getSourceDiaryId();
            if (source != null && !source.isBlank()) {
                if (diaries.ownedDiary(openId, source) == null) return ApiResponse.error("来源日记已删除或不可用");
                todoItem.setSourceDiaryIds(new JSONArray(List.of(source)).toString());
                if (todoItem.getSourceType() != TodoItem.SourceType.AI) todoItem.setSourceType(TodoItem.SourceType.DIARY);
            } else {
                if (todoItem.getSourceType() == TodoItem.SourceType.AI) return ApiResponse.error("请选择来源日记");
                todoItem.setSourceType(TodoItem.SourceType.MANUAL);
            }
            if (!todoItem.isUpdatePlan() && todoItem.getPlannedDate() == null) todoItem.setPlannedDate(todoItem.getDueDate());
            todoItem.setCompletedAt(todoItem.getStatus() == TodoItem.Status.COMPLETED ? LocalDateTime.now() : null);
            if (todoItem.getCategory() == null) {
                todoItem.setCategory(TodoItem.Category.PROJECT);
            }
            if (todoItem.getCreatedDate() == null) {
                todoItem.setCreatedDate(LocalDate.now());
            }
            if (todoItem.getStatus() == null) {
                todoItem.setStatus(TodoItem.Status.PENDING);
            }
            if (todoItem.getPriority() == null) {
                todoItem.setPriority(TodoItem.Priority.MEDIUM);
            }

            int result = todoItemDao.insert(todoItem);
            if (result > 0) {
                return ApiResponse.success("创建成功", todoItem.getId().toString());
            } else {
                return ApiResponse.error("创建失败");
            }
        } catch (DuplicateKeyException e) {
            return ApiResponse.error("这条建议已添加");
        } catch (Exception e) {
            logger.error("创建待做事项失败", e);
            return ApiResponse.error("创建失败");
        }
    }

    /**
     * 更新待做事项
     */
    @PutMapping("/update")
    public Map<String, Object> updateTodo(@RequestBody TodoItem todoItem, @RequestAttribute("openid") String openId) {
        todoItem.setOpenId(openId);
        try {
            if (todoItem.getId() == null || (todoItem.getTitle() != null && todoItem.getTitle().isBlank())) {
                return ApiResponse.error("待办或标题无效");
            }
            int result = todoItemDao.update(todoItem);
            if (result > 0) {
                return ApiResponse.success("更新成功", todoItem.getId().toString());
            } else {
                return ApiResponse.error("更新失败");
            }
        } catch (Exception e) {
            logger.error("更新待做事项失败", e);
            return ApiResponse.error("更新失败");
        }
    }

    /**
     * 更新待做事项状态
     */
    @PutMapping("/updateStatus")
    public Map<String, Object> updateTodoStatus(
            @RequestAttribute("openid") String openId,
            @RequestParam Long id,
            @RequestParam TodoItem.Status status) {
        try {
            int result = todoItemDao.updateStatus(openId, id, status);
            if (result > 0) {
                return ApiResponse.success("状态更新成功", true);
            } else {
                return ApiResponse.error("状态更新失败");
            }
        } catch (Exception e) {
            logger.error("更新待做事项状态失败", e);
            return ApiResponse.error("状态更新失败");
        }
    }

    /**
     * 删除待做事项
     */
    @DeleteMapping("/{id}")
    public Map<String, Object> deleteTodo(@PathVariable Long id, @RequestAttribute("openid") String openId) {
        try {
            int result = todoItemDao.deleteById(openId, id);
            if (result > 0) {
                return ApiResponse.success("删除成功", true);
            } else {
                return ApiResponse.error("删除失败");
            }
        } catch (Exception e) {
            logger.error("删除待做事项失败", e);
            return ApiResponse.error("删除失败");
        }
    }

    @PostMapping({"/suggestions", "/analyze"})
    public Map<String, Object> suggestions(@RequestAttribute("openid") String owner,
            @RequestParam(required=false) String diaryId) {
        try {
            return ApiResponse.success(todoAnalysisService.suggest(owner, diaryId));
        } catch (IllegalStateException e) {
            return ApiResponse.error(e.getMessage());
        } catch (Exception e) {
            return ApiResponse.error("AI 服务暂时不可用，请稍后重试或手动添加");
        }
    }

    @PostMapping("/analyze/all")
    public Map<String, Object> analyzeAllUsers() {
        return ApiResponse.error("已停用批量分析，请选择单篇日记");
    }
}
