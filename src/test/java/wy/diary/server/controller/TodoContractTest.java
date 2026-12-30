package wy.diary.server.controller;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import wy.diary.server.dao.TodoItemDao;
import wy.diary.server.entity.TodoItem;
import wy.diary.server.util.TokenInterceptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TodoContractTest {
    private final TodoItemDao dao = mock(TodoItemDao.class);
    private final wy.diary.server.mapper.DiaryMapper diaries = mock(wy.diary.server.mapper.DiaryMapper.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var controller = new TodoController();
        ReflectionTestUtils.setField(controller, "todoItemDao", dao);
        ReflectionTestUtils.setField(controller, "diaries", diaries);
        var jwt = mock(wy.diary.server.util.JwtUtil.class);
        when(jwt.getOpenidFromToken("fixture")).thenReturn("mobile");
        var auth = new TokenInterceptor(jwt, null, "android-owner");
        mvc = MockMvcBuilders.standaloneSetup(controller).addInterceptors(auth).build();
    }

    @Test
    void createUsesAuthenticatedOwnerAndGeneratedKey() throws Exception {
        when(dao.insert(any())).thenAnswer(call -> {
            TodoItem item = call.getArgument(0);
            assertEquals("mobile", item.getOpenId());
            assertEquals("工作", item.getCategoryLabel());
            assertEquals(TodoItem.Category.PROJECT, item.getCategory());
            assertNull(item.getId());
            item.setId(42L);
            return 1;
        });
        mvc.perform(post("/api/todo/create").header("Authorization", "Bearer fixture")
                .contentType("application/json").content("""
                {"openId":"other","id":5,"title":"test","categoryLabel":"工作","tagsJson":"[]","priority":"HIGH"}
                """)).andExpect(jsonPath("$.data").value("42"));
    }

    @Test
    void listAndMutationsRespectOwner() throws Exception {
        var item = new TodoItem();
        item.setId(42L);
        item.setOpenId("mobile");
        when(dao.selectByOpenId("mobile")).thenReturn(List.of(item));
        mvc.perform(get("/api/todo/list")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/todo/list?openId=other").header("Authorization", "Bearer fixture"))
                .andExpect(jsonPath("$.data[0].id").value(42))
                .andExpect(jsonPath("$.data[0].openId").doesNotExist());
        when(dao.updateStatus("mobile", 42L, TodoItem.Status.COMPLETED)).thenReturn(1);
        mvc.perform(put("/api/todo/updateStatus?id=42&status=COMPLETED").header("Authorization","Bearer fixture"))
                .andExpect(jsonPath("$.data").value(true));
        mvc.perform(delete("/api/todo/43").header("Authorization","Bearer fixture"))
                .andExpect(jsonPath("$.status").value("error"));
        verify(dao).deleteById("mobile", 43L);
        mvc.perform(post("/api/todo/analyze/all").header("Authorization","Bearer fixture"))
                .andExpect(jsonPath("$.message").value("已停用批量分析，请选择单篇日记"));
    }

    @Test
    void onlyLinkOwnedDiary() throws Exception {
        String body = """
            {"title":"test","sourceDiaryId":"selected","sourceType":"AI","sourceDiaryIds":"forged"}
            """;
        mvc.perform(post("/api/todo/create").header("Authorization","Bearer fixture")
                .contentType("application/json").content(body)).andExpect(jsonPath("$.status").value("error"));
        verifyNoInteractions(dao);
        when(diaries.ownedDiary("mobile", "selected")).thenReturn(new wy.diary.server.entity.Diary());
        when(dao.insert(any())).thenAnswer(call -> {
            TodoItem item = call.getArgument(0);
            assertEquals("[\"selected\"]", item.getSourceDiaryIds());
            assertEquals(TodoItem.SourceType.AI, item.getSourceType());
            item.setId(7L);
            return 1;
        });
        mvc.perform(post("/api/todo/create").header("Authorization","Bearer fixture")
                .contentType("application/json").content(body)).andExpect(jsonPath("$.data").value("7"));
    }

    @Test
    void mapperScopesEveryIdOperation() throws Exception {
        var config = new Configuration();
        String path = "mapper/TodoItemMapper.xml";
        try (var xml = getClass().getClassLoader().getResourceAsStream(path)) {
            new XMLMapperBuilder(xml, config, path, config.getSqlFragments()).parse();
        }
        for (var method : List.of("selectById", "update", "updateStatus", "deleteById")) {
            var statement = config.getMappedStatement("wy.diary.server.mapper.TodoItemMapper." + method);
            String sql = statement.getBoundSql(Map.of("title","test","tagsJson","[]")).getSql();
            assertTrue(sql.contains("WHERE id = ? AND open_id = ? AND deleted = 0"), sql);
        }
    }
}
