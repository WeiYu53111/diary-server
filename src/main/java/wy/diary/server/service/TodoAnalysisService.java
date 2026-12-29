package wy.diary.server.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import wy.diary.server.entity.Diary;
import wy.diary.server.entity.TodoItem;
import wy.diary.server.mapper.DiaryMapper;
import wy.diary.server.mapper.TodoItemMapper;

import java.time.LocalDate;
import java.util.*;

/** 仅按请求读取当前用户选择的单篇日记，候选项不会在这里落库。 */
@Service
public class TodoAnalysisService {
    private final DiaryMapper diaries;
    private final TodoItemMapper todos;
    private final ObjectMapper json;
    private final RestTemplate client;

    @Value("${ai.api.url:}") private String url;
    @Value("${ai.api.key:}") private String key;

    public TodoAnalysisService(DiaryMapper diaries, TodoItemMapper todos, ObjectMapper json) {
        this.diaries = diaries;
        this.todos = todos;
        this.json = json;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(30000);
        this.client = new RestTemplate(factory);
    }

    public record Suggestion(String title, String description, LocalDate dueDate, TodoItem.Priority priority) {}

    public List<Suggestion> suggest(String owner, String id) throws Exception {
        if (id == null || id.isBlank()) throw new IllegalStateException("请先选择一篇日记");
        Diary diary = diaries.ownedDiary(owner, id);
        if (diary == null) throw new IllegalStateException("来源日记已删除或不可用");
        if (url == null || url.isBlank()) throw new IllegalStateException("尚未配置 AI 服务，请手动添加");
        String content = diary.getEditorContent();
        if (content == null || content.isBlank()) return List.of();

        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (key != null && !key.isBlank()) headers.setBearerAuth(key);
        var body = Map.of("analysisType", "todo_extraction", "categories", List.of("PROJECT","HABIT"),
                "diaries", List.of(Map.of("date", Objects.toString(diary.getLogTime(), ""), "content", content)));
        String result = client.postForObject(url, new HttpEntity<>(body, headers), String.class);
        if (result == null) throw new IllegalStateException("AI 未返回结果，请重试");
        JsonNode rows = json.readTree(result).path("todos");
        if (!rows.isArray()) throw new IllegalStateException("AI 返回格式异常，请重试");

        Set<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        seen.addAll(todos.confirmedTitles(owner, json.writeValueAsString(List.of(id))));
        List<Suggestion> suggestions = new ArrayList<>();
        for (JsonNode row : rows) {
            String title = row.path("title").asText("").trim();
            if (title.isBlank() || title.length() > 255 || !seen.add(title)) continue;
            LocalDate due = null;
            try { due = LocalDate.parse(row.path("dueDate").asText("")); }
            catch (java.time.format.DateTimeParseException ignored) { }
            TodoItem.Priority priority;
            try { priority = TodoItem.Priority.valueOf(row.path("priority").asText("").toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException ignored) { priority = TodoItem.Priority.MEDIUM; }
            suggestions.add(new Suggestion(title, row.path("description").asText(""), due, priority));
            if (suggestions.size() == 20) break;
        }
        return suggestions;
    }
}
