package io.dispatch.api;

import io.dispatch.DispatchSettings;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;

@Entity
@Table(name = "users")
class Account {
    @Id private String username;
    @Column(name = "password_hash") private String passwordHash;

    protected Account() {}
    String username() { return username; }
    String passwordHash() { return passwordHash; }
}

interface AccountRepository extends JpaRepository<Account, String> {}

@Configuration(proxyBeanMethods = false)
@Profile("api")
class Accounts {
    @Bean
    UserDetailsService accountDetails(AccountRepository accounts, JdbcTemplate db) {
        return name -> {
            Account account = accounts.findById(name).orElseThrow(() -> new UsernameNotFoundException("Unknown account"));
            var roles = db.queryForList("select role from user_roles where username=?", String.class, name);
            return User.withUsername(account.username()).password(account.passwordHash()).roles(roles.toArray(String[]::new)).build();
        };
    }

    @Bean
    ApplicationRunner bootstrapAccounts(DispatchSettings settings, PasswordEncoder encoder,
                                        JdbcTemplate db, TransactionTemplate transactions) {
        return args -> transactions.executeWithoutResult(status -> {
            bootstrap(db, encoder, "admin", "ADMIN", settings.adminPassword());
            bootstrap(db, encoder, "developer", "DEVELOPER", settings.developerPassword());
            bootstrap(db, encoder, "viewer", "VIEWER", settings.viewerPassword());
        });
    }

    private void bootstrap(JdbcTemplate db, PasswordEncoder encoder, String user, String role, String password) {
        if (password == null || password.isEmpty()) return;
        if (password.length() < 14 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("Bootstrap passwords require at least 14 characters and at most 72 UTF-8 bytes");
        }
        int inserted = db.update("insert into users(username,password_hash) values (?,?) on conflict do nothing", user, encoder.encode(password));
        if (inserted == 1) db.update("insert into user_roles(username,role) values (?,?)", user, role);
    }
}
