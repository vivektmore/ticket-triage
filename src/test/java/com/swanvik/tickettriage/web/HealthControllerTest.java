package com.swanvik.tickettriage.web;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class HealthControllerTest {

    private final DataSource dataSource = mock(DataSource.class);
    private final MockMvc mockMvc =
            MockMvcBuilders.standaloneSetup(new HealthController(dataSource)).build();

    @Test
    void healthIsUpWhenTheDatabaseAnswers() throws Exception {
        databaseAnswers(true);

        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void healthIsDownWithoutDetailsWhenTheDatabaseIsUnreachable() throws Exception {
        when(dataSource.getConnection()).thenThrow(new SQLException("no route to private-host"));

        mockMvc.perform(get("/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(content().string(Matchers.not(Matchers.containsString("private-host"))));
    }

    @Test
    void healthIsDownWhenTheConnectionNoLongerWorks() throws Exception {
        databaseAnswers(false);

        mockMvc.perform(get("/health")).andExpect(status().isServiceUnavailable());
    }

    @Test
    void liveStaysUpWhenTheDatabaseIsUnreachable() throws Exception {
        // Azure restarts the app when this fails, and a restart can't bring the database back.
        when(dataSource.getConnection()).thenThrow(new SQLException("down"));

        mockMvc.perform(get("/live"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    private void databaseAnswers(boolean valid) throws SQLException {
        Connection connection = mock(Connection.class);
        when(connection.isValid(anyInt())).thenReturn(valid);
        when(dataSource.getConnection()).thenReturn(connection);
    }
}
