package com.geopolitical_dude.be_service.validation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ValidationPropertiesTests {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withUserConfiguration(Config.class);

	@Test
	void defaultsApplyWhenNothingIsConfigured() {
		runner.run(context -> {
			var props = context.getBean(ValidationProperties.class);
			assertThat(props.minConfidence()).isEqualTo(0.55);
			assertThat(props.minTitleLength()).isEqualTo(18);
			assertThat(props.maxFutureSkew()).isEqualTo(Duration.ofHours(6));
		});
	}

	@Test
	void overridesAreBound() {
		runner.withPropertyValues(
				"geointel.validation.min-confidence=0.70",
				"geointel.validation.min-title-length=24",
				"geointel.validation.max-future-skew=2h")
				.run(context -> {
					var props = context.getBean(ValidationProperties.class);
					assertThat(props.minConfidence()).isEqualTo(0.70);
					assertThat(props.minTitleLength()).isEqualTo(24);
					assertThat(props.maxFutureSkew()).isEqualTo(Duration.ofHours(2));
				});
	}

	@EnableConfigurationProperties(ValidationProperties.class)
	static class Config {
	}
}
