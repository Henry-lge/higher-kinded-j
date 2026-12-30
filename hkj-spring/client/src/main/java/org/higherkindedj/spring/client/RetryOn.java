// Copyright (c) 2025 - 2026 Magnus Smith
// Licensed under the MIT License. See LICENSE.md in the project root for license information.
package org.higherkindedj.spring.client;

import java.util.Objects;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * Prototype for options A and B: which error responses a retrying copy repeats, by the error a
 * response decodes into, by the raw response, or by both.
 */
public final class RetryOn {

  /** How a rule over the raw response sits beside the rule over the decoded error. */
  private enum Beside {
    /** The response rule decides only where no decoded error fits the error rule. */
    OTHERWISE,
    /** Either rule selects the response. */
    OR
  }

  private final Class<?> errorType;
  private final Predicate<Object> byError;
  private final @Nullable Predicate<? super ClientErrorResponse> byResponse;
  private final Beside beside;
  private final boolean keep;

  private RetryOn(
      Class<?> errorType,
      Predicate<Object> byError,
      @Nullable Predicate<? super ClientErrorResponse> byResponse,
      Beside beside,
      boolean keep) {
    this.errorType = errorType;
    this.byError = byError;
    this.byResponse = byResponse;
    this.beside = beside;
    this.keep = keep;
  }

  /**
   * Option A: repeats a response whose decoded error is an {@code errorType} the rule selects.
   *
   * @param errorType the errors the rule reads
   * @param transientError selects the errors worth repeating
   * @param <E> the error type
   * @return the rule
   */
  public static <E> RetryOn error(Class<E> errorType, Predicate<? super E> transientError) {
    Objects.requireNonNull(transientError, "transientError must not be null");
    return new RetryOn(
        Objects.requireNonNull(errorType, "errorType must not be null"),
        error -> transientError.test(errorType.cast(error)),
        null,
        Beside.OTHERWISE,
        true);
  }

  /**
   * Option B: repeats a response whose decoded error says it is {@link RetryableError#retryable}.
   *
   * @return the rule
   */
  public static RetryOn retryableErrors() {
    return error(RetryableError.class, RetryableError::retryable);
  }

  /**
   * This rule, with one over the raw response for what it cannot judge: a body that does not
   * decode, an error of another type, and a method with no error type.
   *
   * @param rule selects the responses worth repeating
   * @return the two rules
   */
  public RetryOn otherwise(Predicate<? super ClientErrorResponse> rule) {
    return new RetryOn(errorType, byError, rule, Beside.OTHERWISE, keep);
  }

  /**
   * This rule, or one over the raw response: either selects a response.
   *
   * @param rule selects the responses worth repeating
   * @return the two rules
   */
  public RetryOn or(Predicate<? super ClientErrorResponse> rule) {
    return new RetryOn(errorType, byError, rule, Beside.OR, keep);
  }

  /**
   * For the measurement only: this rule, with the decoded error dropped, so that the client decodes
   * the last response again.
   *
   * @return the rule that keeps nothing
   */
  public RetryOn droppingTheError() {
    return new RetryOn(errorType, byError, byResponse, beside, false);
  }

  boolean keeps() {
    return keep;
  }

  /** Whether to repeat the response. The outcome is null for a method with no decoder. */
  boolean selects(ClientErrorResponse response, @Nullable Outcome outcome) {
    boolean judged = outcome != null && errorType.isInstance(outcome.error());
    if (judged && byError.test(outcome.error())) {
      return true;
    }
    return (!judged || beside == Beside.OR) && byResponse != null && byResponse.test(response);
  }

  /** What one response decoded into: the error, or what the decoder threw. */
  record Outcome(@Nullable Object error, @Nullable RuntimeException failure) {

    static Outcome of(ResponseErrorDecoder<?> decoder, ClientErrorResponse response) {
      try {
        return new Outcome(decoder.decode(response), null);
      } catch (RuntimeException undecodable) {
        // Kept, not thrown: the policy must not see it as a failure of the exchange
        return new Outcome(null, undecodable);
      }
    }
  }

  /** The last response of a call, with what it decoded into. It never leaves the client. */
  static final class Decoded extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient Outcome outcome;

    Decoded(Outcome outcome, Throwable response) {
      super(null, response, false, false);
      this.outcome = outcome;
    }

    /** The error, or the decoder's exception thrown as the client throws it today. */
    @SuppressWarnings("unchecked") // the decoder that gave it is the method's own
    <E> E error() {
      if (outcome.failure() != null) {
        throw outcome.failure();
      }
      return (E) Objects.requireNonNull(outcome.error());
    }
  }
}
