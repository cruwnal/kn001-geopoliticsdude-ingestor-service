package com.geopolitical_dude.be_service.validation;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Settings under {@code geointel.validation.*} governing the pre-persistence validation gate. */
@ConfigurationProperties("geointel.validation")
public record ValidationProperties(
		@DefaultValue("0.55") double minConfidence,
		@DefaultValue("18") int minTitleLength,
		@DefaultValue("6h") Duration maxFutureSkew) {

	public ValidationProperties {
		if (!Double.isFinite(minConfidence) || minConfidence < 0.0 || minConfidence > 1.0) {
			throw new IllegalArgumentException("geointel.validation.min-confidence must be within [0.0, 1.0]");
		}
		if (minTitleLength < 1) {
			throw new IllegalArgumentException("geointel.validation.min-title-length must be positive");
		}
		if (maxFutureSkew == null || maxFutureSkew.isNegative()) {
			throw new IllegalArgumentException("geointel.validation.max-future-skew must not be negative");
		}
	}

	public static ValidationProperties defaults() {
		return new ValidationProperties(0.55, 18, Duration.ofHours(6));
	}
}
