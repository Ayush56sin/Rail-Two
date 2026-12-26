package in.loco;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("demo")
class DemoSchedule {
    private final JdbcTemplate db;
    DemoSchedule(JdbcTemplate db) { this.db=db; }

    @Scheduled(fixedDelay=3600000)
    public void refresh() {
        db.execute("SELECT extend_demo_schedule()");
    }
}
