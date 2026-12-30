// Copyright (c) 2025 - 2026 Magnus Smith
// Licensed under the MIT License. See LICENSE.md in the project root for license information.
package org.higherkindedj.spring.retrycomparison;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.concurrent.atomic.AtomicInteger;
import org.higherkindedj.hkt.maybe.Maybe;
import org.higherkindedj.spring.client.ClientErrorResponse;
import org.higherkindedj.spring.client.OnUndecodable;
import org.higherkindedj.spring.client.RetryableError;

/** The gateway's errors again, with an answer for a body that does not decode. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
  @JsonSubTypes.Type(value = TolerantError.Declined.class, name = "declined"),
  @JsonSubTypes.Type(value = TolerantError.GatewayBusy.class, name = "busy")
})
public sealed interface TolerantError extends RetryableError {

  /** How often the fallback ran. */
  AtomicInteger FALLBACKS = new AtomicInteger();

  boolean isTransient();

  @Override
  default boolean retryable() {
    return isTransient();
  }

  @OnUndecodable
  static Maybe<TolerantError> unread(ClientErrorResponse response) {
    FALLBACKS.incrementAndGet();
    return Maybe.just(new Unread(response.statusValue()));
  }

  record Declined(String reason) implements TolerantError {
    @Override
    public boolean isTransient() {
      return false;
    }
  }

  record GatewayBusy(String queue) implements TolerantError {
    @Override
    public boolean isTransient() {
      return true;
    }
  }

  record Unread(int status) implements TolerantError {
    @Override
    public boolean isTransient() {
      return status == 503;
    }
  }
}
