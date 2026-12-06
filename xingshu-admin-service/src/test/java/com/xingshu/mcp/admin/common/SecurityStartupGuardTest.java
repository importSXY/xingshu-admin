package com.xingshu.mcp.admin.common;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.xingshu.mcp.admin.auth.AuthMode;
import com.xingshu.mcp.admin.auth.AuthProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * 守卫契约：dev 放行并告警，prod 对空白/弱值/通配 CORS/none 模式一律拒绝启动。
 */
class SecurityStartupGuardTest {

	private static AuthProperties localAuth() {
		AuthProperties properties = new AuthProperties();
		properties.setMode(AuthMode.LOCAL);
		properties.getBootstrap().setEnabled(true);
		properties.getBootstrap().setPassword("a-strong-bootstrap-password");
		return properties;
	}

	private static MockEnvironment prodEnvironment() {
		MockEnvironment env = new MockEnvironment();
		env.setActiveProfiles("prod");
		env.setProperty("xingshu.jwt.secret", "a-strong-random-jwt-secret-with-enough-bytes-123456");
		env.setProperty("xingshu.gateway.internal-token", "a-strong-random-internal-token");
		env.setProperty("xingshu.yapi.aes-key", "a-strong-random-aes-key");
		env.setProperty("spring.datasource.password", "strong-db-password");
		env.setProperty("xingshu.nacos.password", "strong-nacos-password");
		env.setProperty("xingshu.cors.allowed-origins", "https://admin.example.com");
		return env;
	}

	@Test
	void devProfileAllowsDevDefaults() {
		MockEnvironment env = new MockEnvironment();
		env.setActiveProfiles("dev");
		env.setProperty("xingshu.jwt.secret", "dev-only-insecure-jwt-secret-please-override-32bytes");
		env.setProperty("xingshu.gateway.internal-token", "dev-internal-token");
		env.setProperty("xingshu.yapi.aes-key", "dev-only-insecure-yapi-aes-key");
		env.setProperty("spring.datasource.password", "root");
		env.setProperty("xingshu.nacos.password", "nacos");
		AuthProperties auth = localAuth();
		auth.getBootstrap().setPassword("admin123456");

		assertThatCode(() -> new SecurityStartupGuard(env, auth).verify()).doesNotThrowAnyException();
	}

	@Test
	void prodProfileAcceptsStrongConfiguration() {
		assertThatCode(() -> new SecurityStartupGuard(prodEnvironment(), localAuth()).verify())
			.doesNotThrowAnyException();
	}

	@Test
	void prodProfileRejectsDevJwtSecret() {
		MockEnvironment env = prodEnvironment();
		env.setProperty("xingshu.jwt.secret", "dev-only-insecure-jwt-secret-please-override-32bytes");

		assertThatThrownBy(() -> new SecurityStartupGuard(env, localAuth()).verify())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("jwt.secret");
	}

	@Test
	void prodProfileRejectsShortJwtSecret() {
		MockEnvironment env = prodEnvironment();
		env.setProperty("xingshu.jwt.secret", "too-short");

		assertThatThrownBy(() -> new SecurityStartupGuard(env, localAuth()).verify())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("短于");
	}

	@Test
	void prodProfileRejectsDefaultBootstrapPassword() {
		MockEnvironment env = prodEnvironment();
		AuthProperties auth = localAuth();
		auth.getBootstrap().setPassword("admin123456");

		assertThatThrownBy(() -> new SecurityStartupGuard(env, auth).verify())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("BOOTSTRAP_ADMIN_PASSWORD");
	}

	@Test
	void prodProfileRejectsWeakDatabasePassword() {
		MockEnvironment env = prodEnvironment();
		env.setProperty("spring.datasource.password", "root");

		assertThatThrownBy(() -> new SecurityStartupGuard(env, localAuth()).verify())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("MYSQL_PASSWORD");
	}

	@Test
	void prodProfileRejectsWildcardCors() {
		MockEnvironment env = prodEnvironment();
		env.setProperty("xingshu.cors.allowed-origins", "https://admin.example.com,*");

		assertThatThrownBy(() -> new SecurityStartupGuard(env, localAuth()).verify())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("allowed-origins");
	}

	@Test
	void prodProfileRejectsAuthModeNone() {
		MockEnvironment env = prodEnvironment();
		AuthProperties auth = localAuth();
		auth.setMode(AuthMode.NONE);

		assertThatThrownBy(() -> new SecurityStartupGuard(env, auth).verify())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("AUTH_MODE=none");
	}
}
