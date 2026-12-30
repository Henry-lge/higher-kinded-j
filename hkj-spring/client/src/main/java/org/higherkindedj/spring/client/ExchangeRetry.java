// Copyright (c) 2025 - 2026 Magnus Smith
// Licensed under the MIT License. See LICENSE.md in the project root for license information.
package org.higherkindedj.spring.client;

import java.io.Serial;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.higherkindedj.hkt.resilience.Retry;
import org.higherkindedj.hkt.resilience.RetryAfterHint;
import org.higherkindedj.hkt.resilience.RetryExhaustedException;
import org.higherkindedj.hkt.resilience.RetryPolicy;
import org.higherkindedj.hkt.resilience.RetrySignal;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClientResponseException;

/**
 * How a generated client repeats the exchange of a method that is safe to repeat. Every generated
 * client holds one, which repeats nothing until {@link HkjHttpClients#withRetry} gives a copy of
 * the client another. The generated methods that are safe to repeat call {@link #repeating}; the
 * others never consult it.
 *
 * <p>An exchange is repeated before an error response is decoded. An error response is repeated
 * only when {@code retryOn} selects it, whatever the policy's predicate says. The policy sees it as
 * a failure whose cause is the response's exception and whose hint is the response's {@code
 * Retry-After}, so a policy given {@code delayFrom(RetryAfterHint::read)} waits as long as the
 * server asks. When the attempts run out on an error response, or an interrupt stops the retry
 * after one, the last response is thrown as the exchange threw it, and the client decodes it as it
 * decodes any. So is one a retry listener stops the retry with, by rethrowing the event's failure.
 * Every other failure the exchange throws is repeated as the policy's predicate says, which {@link
 * HkjHttpClients#isTransportFailure} narrows to a failure to reach the server or to read its
 * answer. Nothing that reports an interrupt is repeated, whatever {@code retryOn} or the predicate
 * says, since a client may clear the interrupt status as it reports one: an {@code
 * InterruptedException} in its chain, or a bare {@code InterruptedIOException}, which is how Jetty
 * reports one. An error response that reports one is thrown as the exchange threw it.
 */
public final class ExchangeRetry {

  private static final ExchangeRetry NONE =
      new ExchangeRetry(_ -> false, null, RetryPolicy.noRetry());

  private final Predicate<? super ClientErrorResponse> retryOn;
  private final RetryPolicy policy;
  private final @Nullable RetryOn byError;

  private ExchangeRetry(
      Predicate<? super ClientErrorResponse> retryOn,
      @Nullable RetryOn byError,
      RetryPolicy given) {
    this.byError = byError;
    this.retryOn = retryOn;
    // A reported interrupt stops the retry, and retryOn alone decides any other error response, so
    // the policy's predicate sees neither
    this.policy =
        given.retryIf(
            failure ->
                !Causes.reportsInterrupt(failure)
                    && (failure instanceof SelectedResponse
                        || (!(failure instanceof RestClientResponseException)
                            && !(failure instanceof RetryOn.Decoded)
                            && given.shouldRetry(failure))));
  }

  /**
   * The retry a generated client starts with, which repeats nothing.
   *
   * @return the retry that runs each exchange once
   */
  public static ExchangeRetry none() {
    return NONE;
  }

  /**
   * A retry that repeats an exchange as {@code policy} says, and an error response that {@code
   * retryOn} selects.
   */
  static ExchangeRetry of(Predicate<? super ClientErrorResponse> retryOn, RetryPolicy policy) {
    return new ExchangeRetry(
        Objects.requireNonNull(retryOn, "retryOn must not be null"),
        null,
        Objects.requireNonNull(policy, "policy must not be null"));
  }

  /** Prototype: a retry that also reads the error a response decodes into. */
  static ExchangeRetry of(RetryOn rule, RetryPolicy policy) {
    Objects.requireNonNull(rule, "retryOn must not be null");
    return new ExchangeRetry(
        response -> rule.selects(response, null),
        rule,
        Objects.requireNonNull(policy, "policy must not be null"));
  }

  /**
   * Prototype: the exchange, repeated as this retry says, for a method whose error responses {@code
   * decoder} decodes. A retry with a rule over the raw response alone never calls the decoder.
   *
   * @param exchange makes the HTTP call; must not be null
   * @param decoder the method's decoder; must not be null
   * @param <T> what the exchange returns
   * @return an exchange that repeats {@code exchange} as this retry says
   */
  public <T> Supplier<T> repeating(Supplier<T> exchange, ResponseErrorDecoder<?> decoder) {
    Objects.requireNonNull(decoder, "decoder must not be null");
    RetryOn rule = byError;
    return rule == null
        ? repeating(exchange)
        : () -> repeat(() -> attempt(exchange, rule, decoder));
  }

  private static <T> T attempt(
      Supplier<T> exchange, RetryOn rule, ResponseErrorDecoder<?> decoder) {
    try {
      return exchange.get();
    } catch (RestClientResponseException e) {
      ClientErrorResponse response = HkjClientExchange.toErrorResponse(e);
      RetryOn.Outcome outcome = RetryOn.Outcome.of(decoder, response);
      RetryOn.@Nullable Outcome kept = rule.keeps() ? outcome : null;
      if (rule.selects(response, outcome)) {
        throw new SelectedResponse(e, kept);
      }
      throw kept == null ? e : new RetryOn.Decoded(kept, e);
    }
  }

  /**
   * The exchange, repeated as this retry says. The retry a client starts with gives it back as it
   * is.
   *
   * @param exchange makes the HTTP call; must not be null, and must not return null: a null result
   *     fails that attempt, so the call is made again as for any other failure the policy retries
   * @param <T> what the exchange returns
   * @return an exchange that repeats {@code exchange} as this retry says
   * @throws NullPointerException if exchange is null
   */
  public <T> Supplier<T> repeating(Supplier<T> exchange) {
    Objects.requireNonNull(exchange, "exchange must not be null");
    return this == NONE ? exchange : () -> repeat(() -> attempt(exchange));
  }

  private <T> T repeat(Supplier<T> exchange) {
    try {
      return Retry.execute(policy, exchange);
    } catch (RetryExhaustedException e) {
      // The attempts ran out on a selected response, or an interrupt stopped the retry after one
      if (e.getCause() instanceof SelectedResponse selected) {
        throw selected.last();
      }
      throw e;
    } catch (SelectedResponse escaped) {
      // The response reports an interrupt, or a listener rethrew the event's failure to stop the
      // retry
      throw escaped.last();
    }
  }

  private <T> T attempt(Supplier<T> exchange) {
    try {
      return exchange.get();
    } catch (RestClientResponseException e) {
      if (retryOn.test(HkjClientExchange.toErrorResponse(e))) {
        throw new SelectedResponse(e, null);
      }
      throw e;
    }
  }

  /**
   * An error response {@code retryOn} selected, as the policy sees it: a failure whose cause is the
   * response's exception, and whose hint is the response's {@code Retry-After}. A retry listener
   * reads the response's exception from {@link RetrySignal#selected()}.
   */
  private static final class SelectedResponse extends RuntimeException
      implements RetryAfterHint, RetrySignal {

    @Serial private static final long serialVersionUID = 1L;

    private final RestClientResponseException response;
    private final transient RetryOn.@Nullable Outcome kept;

    SelectedResponse(RestClientResponseException response, RetryOn.@Nullable Outcome kept) {
      // Stackless, as a retry throws one each attempt: the cause carries the trace
      super(null, response, false, false);
      this.response = response;
      this.kept = kept;
    }

    /** What the client is given once no attempt is left. */
    RuntimeException last() {
      return kept == null ? response : new RetryOn.Decoded(kept, response);
    }

    @Override
    public Object selected() {
      return response;
    }

    // Built when a listener or a log asks, never on each attempt
    @Override
    public String getMessage() {
      return "error response selected for retry: " + response.getStatusCode();
    }

    // Read when the retry asks, so an HTTP-date is measured from then
    @Override
    public Optional<Duration> retryAfterHint() {
      HttpHeaders headers = response.getResponseHeaders();
      return ClientErrorResponse.parseRetryAfter(
          headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER));
    }
  }
}
