// Copyright (c) 2025 - 2026 Magnus Smith
// Licensed under the MIT License. See LICENSE.md in the project root for license information.
package org.higherkindedj.spring.retrycomparison;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.higherkindedj.spring.client.RetryableError;

/** The gateway's errors. It implements {@link RetryableError} for option B alone. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
  @JsonSubTypes.Type(value = PaymentError.Declined.class, name = "declined"),
  @JsonSubTypes.Type(value = PaymentError.GatewayBusy.class, name = "busy"),
  @JsonSubTypes.Type(value = PaymentError.Duplicate.class, name = "duplicate")
})
public sealed interface PaymentError extends RetryableError {

  boolean isTransient();

  @Override
  default boolean retryable() {
    return isTransient();
  }

  record Declined(String reason) implements PaymentError {
    @Override
    public boolean isTransient() {
      return false;
    }
  }

  record GatewayBusy(String queue) implements PaymentError {
    @Override
    public boolean isTransient() {
      return true;
    }
  }

  record Duplicate(String id) implements PaymentError {
    @Override
    public boolean isTransient() {
      return false;
    }
  }
}
