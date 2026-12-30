// Copyright (c) 2025 - 2026 Magnus Smith
// Licensed under the MIT License. See LICENSE.md in the project root for license information.
package org.higherkindedj.spring.retrycomparison;

import java.util.Map;
import org.higherkindedj.hkt.effect.EitherPath;
import org.higherkindedj.hkt.effect.MaybePath;
import org.higherkindedj.hkt.effect.VTaskPath;
import org.higherkindedj.hkt.either.Either;
import org.higherkindedj.spring.client.HkjHttpClient;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/** A payment gateway: {@code status} is a GET and {@code init} a POST, on one client. */
@HttpExchange("/pay")
@HkjHttpClient
public interface PayApi {

  @GetExchange("/status")
  EitherPath<PaymentError, Map<String, String>> status();

  @GetExchange("/status")
  VTaskPath<Either<PaymentError, Map<String, String>>> statusLater();

  @PostExchange("/init")
  EitherPath<PaymentError, Map<String, String>> init();

  /** The same call, with an error type that answers for a body it cannot decode. */
  @GetExchange("/status")
  EitherPath<TolerantError, Map<String, String>> tolerantStatus();

  /** Declares one variant of the wider error type. */
  @GetExchange("/status")
  EitherPath<PaymentError.GatewayBusy, Map<String, String>> narrowStatus();

  /** A second error type on the same client. */
  @GetExchange("/ledger")
  EitherPath<LedgerError, Map<String, String>> ledger();

  /** No error type, and so no decoder. */
  @GetExchange("/find")
  MaybePath<Map<String, String>> find();
}
