package io.snello.aio;

import io.snello.service.repository.h2.H2JdbcRepository;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class H2JdbcRepositoryRandomSortTest {

    @Test
    void randomSortWorksForTableAndSelectQueryLists() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:random_sort;DB_CLOSE_DELAY=-1");
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE \"random_sort_items\" (id INT PRIMARY KEY)");
            statement.execute("INSERT INTO \"random_sort_items\" (id) VALUES (1), (2), (3)");
        }

        H2JdbcRepository repository = new H2JdbcRepository(dataSource);
        List<Map<String, Object>> tableRows = repository.list(
                "random_sort_items", null, null, null, null, "random", 0, 0);
        List<Map<String, Object>> queryRows = repository.list(
                "SELECT id FROM \"random_sort_items\"", null, null, "RaNdOm", 0, 0);

        assertEquals(3, tableRows.size());
        assertEquals(3, queryRows.size());
    }
}
