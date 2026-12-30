// Copyright (c) 2025 - 2026 Magnus Smith
// Licensed under the MIT License. See LICENSE.md in the project root for license information.
package org.higherkindedj.spring.client;

/** Prototype for option B: an error type that says itself whether its call is worth repeating. */
public interface RetryableError {

  /**
   * Whether the call that gave this error is worth repeating.
   *
   * @return whether to repeat the call
   */
  boolean retryable();
}
