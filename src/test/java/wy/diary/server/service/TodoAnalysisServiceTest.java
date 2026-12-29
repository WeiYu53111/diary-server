package wy.diary.server.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import wy.diary.server.entity.Diary;
import wy.diary.server.mapper.DiaryMapper;
import wy.diary.server.mapper.TodoItemMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class TodoAnalysisServiceTest {
    final DiaryMapper diaries = mock(DiaryMapper.class);
    final TodoItemMapper todos = mock(TodoItemMapper.class);
    final TodoAnalysisService service = new TodoAnalysisService(diaries, todos, new ObjectMapper());

    @Test void missingOrUnownedDiaryNeverLeavesServer() {
        assertThrows(IllegalStateException.class, () -> service.suggest("one", "other"));
        verifyNoInteractions(todos);
    }

    @Test void unconfiguredAiNeverWritesExampleTasks() {
        when(diaries.ownedDiary("one", "id")).thenReturn(new Diary());
        assertThrows(IllegalStateException.class, () -> service.suggest("one", "id"));
        verifyNoInteractions(todos);
    }

    @Test void suggestionsAreReadOnlyAndDeduplicated() throws Exception {
        var diary = new Diary();
        diary.setEditorContent("selected");
        when(diaries.ownedDiary("one", "id")).thenReturn(diary);
        when(todos.confirmedTitles("one", "[\"id\"]")).thenReturn(List.of("old"));
        ReflectionTestUtils.setField(service, "url", "http://example.invalid/suggest");
        var client = (RestTemplate) ReflectionTestUtils.getField(service, "client");
        var server = MockRestServiceServer.bindTo(client).build();
        server.expect(requestTo("http://example.invalid/suggest"))
            .andExpect(jsonPath("$.diaries.length()").value(1))
            .andExpect(jsonPath("$.diaries[0].content").value("selected"))
            .andRespond(withSuccess("""
                {"todos":[{"title":"old"},{"title":"new"},{"title":" NEW "},{"title":" "}]}
                """, MediaType.APPLICATION_JSON));
        var items = service.suggest("one", "id");
        assertEquals(1, items.size());
        assertEquals("new", items.get(0).title());
        verify(todos).confirmedTitles("one", "[\"id\"]");
        verifyNoMoreInteractions(todos);
        server.verify();
    }
}
