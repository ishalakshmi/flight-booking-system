package com.aero.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

/**
 * Non-destructive database set-up and versioned migrations (one database for
 * AERO and FlightBooking).
 *
 * <ol>
 *   <li><b>Empty database</b> (first start): either restore a full backup
 *       ({@code aero.db.restore-from}, e.g. a {@code SCRIPT TO} dump of the
 *       former in-memory database) or create the baseline schema and, in
 *       development, load the demo seed data plus the optional local import.</li>
 *   <li><b>Existing database without version table</b>: adopted as baseline
 *       (version 2) – nothing is dropped or re-seeded.</li>
 *   <li><b>Versioned migrations</b> (classpath db/migration/V{n}__*.sql) run
 *       once each, in order, and are recorded in {@code schema_version}.</li>
 * </ol>
 * Existing records are never deleted: the old "drop and re-seed on every
 * start" behaviour of spring.sql.init is switched off (spring.sql.init.mode=never).
 */
@Configuration
public class DatabaseMigrator {

    private static final Logger log = LoggerFactory.getLogger(DatabaseMigrator.class);
    static final int BASELINE = 2;
    static final List<String> MIGRATIONS = List.of(
            "classpath:db/migration/V3__payments_meals_accounts_boarding.sql",
            "classpath:db/migration/V4__pnr_issued_on_payment.sql",
            "classpath:db/migration/V5__airports_and_fare_categories.sql",
            "classpath:db/migration/V6__razorpay_upi_qr.sql");

    @Bean
    public MigrationResult databaseMigration(DataSource dataSource, ResourceLoader resources,
                                             @Value("${aero.db.migrate:true}") boolean migrate,
                                             @Value("${aero.db.seed-demo-data:true}") boolean seedDemoData,
                                             @Value("${aero.db.restore-from:}") String restoreFrom,
                                             @Value("${aero.db.local-import:}") String localImport) throws Exception {
        if (!migrate) {
            log.info("Database migration disabled (aero.db.migrate=false).");
            return new MigrationResult(-1, "disabled");
        }
        try (Connection c = dataSource.getConnection()) {
            String setup = "existing database";
            if (!tableExists(c, "SCHEMA_VERSION")) {
                if (!tableExists(c, "FLIGHTS") && !tableExists(c, "USERS")) {
                    setup = initialiseEmptyDatabase(c, resources, seedDemoData, restoreFrom, localImport);
                } else {
                    setup = "existing schema adopted as baseline";
                }
                try (Statement s = c.createStatement()) {
                    s.execute("CREATE TABLE IF NOT EXISTS schema_version (version INT PRIMARY KEY, " +
                            "description VARCHAR(200) NOT NULL, applied_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
                    s.execute("MERGE INTO schema_version (version, description) KEY (version) VALUES ("
                            + BASELINE + ", 'baseline: unified AERO + FlightBooking schema')");
                }
            }
            int version = currentVersion(c);
            for (String location : MIGRATIONS) {
                int v = versionOf(location);
                if (v <= version) continue;
                log.info("Applying database migration {}", location);
                ScriptUtils.executeSqlScript(c, new EncodedResource(resources.getResource(location), StandardCharsets.UTF_8));
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO schema_version (version, description) VALUES (?, ?)")) {
                    ps.setInt(1, v);
                    ps.setString(2, location.substring(location.lastIndexOf('/') + 1));
                    ps.executeUpdate();
                }
                version = v;
            }
            log.info("Database ready ({}), schema version {}.", setup, version);
            return new MigrationResult(version, setup);
        }
    }

    private String initialiseEmptyDatabase(Connection c, ResourceLoader resources, boolean seedDemoData,
                                           String restoreFrom, String localImport) throws Exception {
        if (restoreFrom != null && !restoreFrom.isBlank()) {
            Path file = Path.of(restoreFrom.trim());
            if (!Files.isRegularFile(file)) {
                throw new IllegalStateException("aero.db.restore-from points to a missing file: " + file.toAbsolutePath());
            }
            try (PreparedStatement ps = c.prepareStatement("RUNSCRIPT FROM ?")) {
                ps.setString(1, file.toAbsolutePath().toString());
                ps.execute();
            }
            log.info("Empty database restored from backup {}", file.toAbsolutePath());
            return "restored from " + file.getFileName();
        }
        run(c, resources, "classpath:schema.sql");
        run(c, resources, "classpath:flightbooking-sql/schema.sql");
        if (!seedDemoData) {
            return "new empty schema";
        }
        run(c, resources, "classpath:data.sql");
        run(c, resources, "classpath:flightbooking-sql/data.sql");
        if (localImport != null && !localImport.isBlank()) {
            Resource r = resources.getResource(localImport.trim());
            if (r.exists()) {
                ScriptUtils.executeSqlScript(c, new EncodedResource(r, StandardCharsets.UTF_8));
                log.info("Local data imported from {}", localImport);
            }
        }
        return "new schema with seed data";
    }

    private static void run(Connection c, ResourceLoader resources, String location) {
        ScriptUtils.executeSqlScript(c, new EncodedResource(resources.getResource(location), StandardCharsets.UTF_8));
    }

    private static boolean tableExists(Connection c, String table) throws Exception {
        try (ResultSet rs = c.getMetaData().getTables(null, "PUBLIC", table, null)) {
            return rs.next();
        }
    }

    private static int currentVersion(Connection c) throws Exception {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT MAX(version) FROM schema_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static int versionOf(String location) {
        String name = location.substring(location.lastIndexOf('/') + 1);
        return Integer.parseInt(name.substring(1, name.indexOf("__")));
    }

    /** Marker bean: other components that need the final schema can depend on it. */
    public record MigrationResult(int version, String setup) {}
}
