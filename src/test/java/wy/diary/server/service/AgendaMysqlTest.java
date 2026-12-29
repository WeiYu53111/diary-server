package wy.diary.server.service;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import wy.diary.server.entity.TodoItem;
import wy.diary.server.mapper.*;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="AGENDA_TEST_URL", matches=".+")
class AgendaMysqlTest {
    @Test void pagingAndMutations() throws Exception {
        var data = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", System.getenv("AGENDA_TEST_URL"),
                System.getenv("AGENDA_TEST_USER"), System.getenv("AGENDA_TEST_PASSWORD"));
        var conf = new Configuration(new Environment("test",new JdbcTransactionFactory(),data));
        for (String mapper : List.of("TodoItemMapper","DiaryMapper")) {
            String path = "mapper/" + mapper + ".xml";
            try (var in = getClass().getClassLoader().getResourceAsStream(path)) {
                new XMLMapperBuilder(in, conf, path, conf.getSqlFragments()).parse();
            }
        }
        try (var session = new SqlSessionFactoryBuilder().build(conf).openSession(false)) {
            var mapper = session.getMapper(TodoItemMapper.class);
            var owner = UUID.randomUUID().toString();
            var now = LocalDate.now();
            try (var stmt = session.getConnection().prepareStatement("""
                INSERT INTO todo_item(open_id,title,category,priority,created_date,planned_date)
                VALUES (?,?,'PROJECT','HIGH',?,?)
                """)) {
                for (int i = 0; i < 1000; i++) {
                    stmt.setString(1, owner);
                    stmt.setString(2, "task " + i);
                    stmt.setObject(3, now);
                    stmt.setObject(4, now.plusDays(i % 2));
                    stmt.addBatch();
                }
                stmt.executeBatch();
            }
            var ids = new HashSet<Long>();
            for (int start = 0; start < 1000; start += 30) {
                var query = new AgendaQuery(owner,"ALL",now,"",false,null,null,null,start,30);
                for (var row : mapper.agenda(query)) assertTrue(ids.add(row.getId()));
            }
            assertEquals(1000,ids.size());
            var today = new AgendaQuery(owner,"TODAY",now,"",false,null,null,null,0,30);
            assertEquals(500,mapper.agendaCount(today));
            assertEquals(500,mapper.agendaCount(new AgendaQuery(owner,"FUTURE",now,"task",true,now.plusDays(1),null,"PENDING",0,30)));
            long id = mapper.agenda(today).get(0).getId();
            assertEquals(0,mapper.updateStatus("other",id,TodoItem.Status.COMPLETED));
            assertEquals(1,mapper.updateStatus(owner,id,TodoItem.Status.COMPLETED));
            assertNotNull(mapper.selectById(owner,id).getCompletedAt());
            assertEquals(1,((Number)mapper.todayCounts(today).get("done")).intValue());
            assertEquals(1,mapper.agendaCount(new AgendaQuery(owner,"DONE",now,"",false,now,now,null,0,30)));
            var nextDay = new AgendaQuery(owner,"TODAY",now.plusDays(1),"",false,null,null,null,0,30);
            assertEquals(999,mapper.agendaCount(nextDay));
            var previousCompletion = mapper.selectById(owner,id).getCompletedAt();
            mapper.updateStatus(owner,id,TodoItem.Status.COMPLETED);
            assertEquals(previousCompletion, mapper.selectById(owner,id).getCompletedAt());
            mapper.updateStatus(owner,id,TodoItem.Status.PENDING);
            assertNull(mapper.selectById(owner,id).getCompletedAt());
            assertEquals(0,mapper.reschedule("other",id,now.plusDays(1)));
            mapper.reschedule(owner,id,now.plusDays(1));
            assertEquals(499,mapper.agendaCount(today));
            var edited = new TodoItem();
            edited.setId(id);
            edited.setOpenId(owner);
            edited.setUpdatePlan(true);
            edited.setTagsJson("[]");
            edited.setDueDate(now.minusDays(1));
            mapper.update(edited);
            assertNull(mapper.selectById(owner,id).getPlannedDate());
            assertEquals(500,mapper.agendaCount(today));
            mapper.reschedule(owner,id,now.plusDays(1));
            assertEquals(500,mapper.agendaCount(today), "延期后保留已逾期事项");
            edited.setDueDate(null);
            mapper.update(edited);
            assertEquals(499,mapper.agendaCount(today));
            assertEquals(1000,mapper.agendaCount(new AgendaQuery(owner,"ALL",now,"",false,null,null,null,0,30)));
            var item = new TodoItem();
            item.setTitle("AI"); item.setSourceType(TodoItem.SourceType.AI);
            item.setSourceDiaryIds("[\"selected\"]"); item.setOpenId(owner);
            item.setCategory(TodoItem.Category.PROJECT); item.setCreatedDate(now);
            item.setPriority(TodoItem.Priority.MEDIUM); item.setStatus(TodoItem.Status.PENDING);
            mapper.insert(item);
            assertThrows(org.apache.ibatis.exceptions.PersistenceException.class, () -> mapper.insert(item));
            session.rollback();
        }
    }
}
