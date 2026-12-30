// Copyright (c) 2025 - 2026 Magnus Smith
// Licensed under the MIT License. See LICENSE.md in the project root for license information.
package org.higherkindedj.spring.retrycomparison;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.higherkindedj.hkt.effect.EitherPath;
import org.higherkindedj.hkt.resilience.RetryAfterHint;
import org.higherkindedj.hkt.resilience.RetryPolicy;
import org.higherkindedj.spring.client.HkjHttpClients;
import org.higherkindedj.spring.client.JsonResponseErrorDecoderFactory;
import org.higherkindedj.spring.client.ResponseErrorDecoder;
import org.higherkindedj.spring.client.ResponseErrorDecoderFactory;
import org.higherkindedj.spring.client.RetryOn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;
import tools.jackson.databind.json.JsonMapper;

/** Prints the comparison: requests, decodes and result, for each row and each option. */
class RetryComparisonTest {

  private record Row(String name, int status, String type, String body) {}

  private record Cell(int requests, int decodes, int fallbacks, String result) {
    @Override
    public String toString() {
      return requests + " / " + decodes + (fallbacks > 0 ? " (" + fallbacks + ")" : "");
    }
  }

  private static final String JSON = "application/json";
  private static final String BUSY =
      "{\"success\":false,\"error\":{\"type\":\"busy\",\"queue\":\"q1\"}}";
  private static final String DECLINED =
      "{\"success\":false,\"error\":{\"type\":\"declined\",\"reason\":\"funds\"}}";

  private static final List<Row> ROWS =
      List.of(
          new Row("R1 503 transient", 503, JSON, BUSY),
          new Row("R2 503 not transient", 503, JSON, DECLINED),
          new Row("R3 503 HTML page", 503, "text/html", "<html><body>Bad gateway</body></html>"),
          new Row("R4 409 not transient", 409, JSON, DECLINED),
          new Row("R5 429 transient", 429, JSON, BUSY),
          new Row("R6 503 other JSON", 503, JSON, "{\"message\":\"upstream down\"}"));

  /**
   * Three attempts, with no wait. Every thrown failure is worth repeating, the policy's default.
   */
  private final RetryPolicy policy = RetryPolicy.fixed(3, Duration.ZERO);

  private final AtomicInteger requests = new AtomicInteger();
  private final AtomicInteger decodes = new AtomicInteger();
  private volatile Row row = ROWS.getFirst();
  private volatile String retryAfter = "";
  private HttpServer server;
  private PayApi client;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          exchange.getRequestBody().readAllBytes();
          byte[] body = row.body().getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", row.type());
          if (!retryAfter.isEmpty()) {
            exchange.getResponseHeaders().set("Retry-After", retryAfter);
          }
          exchange.sendResponseHeaders(row.status(), body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    RestClient rest =
        RestClient.builder().baseUrl("http://127.0.0.1:" + server.getAddress().getPort()).build();
    client =
        new PayApiClient(
            HttpServiceProxyFactory.builderFor(RestClientAdapter.create(rest))
                .build()
                .createClient(PayApiHttpExchange.class),
            counting(new JsonResponseErrorDecoderFactory(JsonMapper.builder().build())));
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private ResponseErrorDecoderFactory counting(ResponseErrorDecoderFactory factory) {
    return new ResponseErrorDecoderFactory() {
      @Override
      public <E> ResponseErrorDecoder<E> create(Class<E> errorType) {
        ResponseErrorDecoder<E> decoder = factory.create(errorType);
        return response -> {
          decodes.incrementAndGet();
          return decoder.decode(response);
        };
      }

      @Override
      public <E> ResponseErrorDecoder<E> plain(Class<E> errorType) {
        return factory.plain(errorType);
      }
    };
  }

  private Map<String, PayApi> options() {
    Map<String, PayApi> options = new LinkedHashMap<>();
    options.put(
        "today, 503", HkjHttpClients.withRetry(client, r -> r.statusValue() == 503, policy));
    options.put(
        "C, 503 or 429",
        HkjHttpClients.withRetry(
            client, r -> r.statusValue() == 503 || r.statusValue() == 429, policy));
    RetryOn byError = RetryOn.error(PaymentError.class, PaymentError::isTransient);
    // The two families of error share no type, so the tolerant methods get a copy of their own
    options.put("A", HkjHttpClients.withRetry(client, byError, policy));
    options.put(
        "A or 503",
        HkjHttpClients.withRetry(client, byError.or(r -> r.statusValue() == 503), policy));
    options.put(
        "A otherwise 503",
        HkjHttpClients.withRetry(client, byError.otherwise(r -> r.statusValue() == 503), policy));
    options.put("B", HkjHttpClients.withRetry(client, RetryOn.retryableErrors(), policy));
    options.put(
        "B otherwise 503",
        HkjHttpClients.withRetry(
            client, RetryOn.retryableErrors().otherwise(r -> r.statusValue() == 503), policy));
    options.put(
        "A otherwise 503, dropped",
        HkjHttpClients.withRetry(
            client, byError.otherwise(r -> r.statusValue() == 503).droppingTheError(), policy));
    return options;
  }

  private Map<String, PayApi> tolerantOptions() {
    Map<String, PayApi> options = new LinkedHashMap<>(options());
    RetryOn byError = RetryOn.error(TolerantError.class, TolerantError::isTransient);
    options.put("A", HkjHttpClients.withRetry(client, byError, policy));
    options.put(
        "A or 503",
        HkjHttpClients.withRetry(client, byError.or(r -> r.statusValue() == 503), policy));
    options.put(
        "A otherwise 503",
        HkjHttpClients.withRetry(client, byError.otherwise(r -> r.statusValue() == 503), policy));
    options.put(
        "A otherwise 503, dropped",
        HkjHttpClients.withRetry(
            client, byError.otherwise(r -> r.statusValue() == 503).droppingTheError(), policy));
    return options;
  }

  private Cell measure(PayApi api, Function<PayApi, EitherPath<?, ?>> call) {
    requests.set(0);
    decodes.set(0);
    TolerantError.FALLBACKS.set(0);
    String result;
    try {
      result = String.valueOf(call.apply(api).run());
    } catch (RuntimeException e) {
      result = e.getClass().getSimpleName();
    }
    return new Cell(requests.get(), decodes.get(), TolerantError.FALLBACKS.get(), result);
  }

  private Map<String, List<Cell>> table(
      String title, Map<String, PayApi> options, Function<PayApi, EitherPath<?, ?>> call) {
    Map<String, List<Cell>> table = new LinkedHashMap<>();
    options.forEach(
        (name, api) -> {
          List<Cell> cells = new ArrayList<>();
          for (Row each : ROWS) {
            row = each;
            cells.add(measure(api, call));
          }
          table.put(name, cells);
        });
    StringBuilder out = new StringBuilder("\n#### " + title + "\n\n| |");
    table.keySet().forEach(name -> out.append(' ').append(name).append(" |"));
    out.append(" caller gets |\n|---|").append("---|".repeat(table.size() + 1)).append('\n');
    for (int i = 0; i < ROWS.size(); i++) {
      out.append("| ").append(ROWS.get(i).name()).append(" |");
      List<String> results = new ArrayList<>();
      for (List<Cell> cells : table.values()) {
        out.append(' ').append(cells.get(i)).append(" |");
        if (!results.contains(cells.get(i).result())) {
          results.add(cells.get(i).result());
        }
      }
      out.append(' ').append(String.join(" ; ", results)).append(" |\n");
    }
    System.out.println(out);
    return table;
  }

  private static List<String> counts(List<Cell> cells) {
    return cells.stream().map(cell -> cell.requests() + " / " + cell.decodes()).toList();
  }

  @Test
  void theRows() {
    Map<String, List<Cell>> plain =
        table("No @OnUndecodable: requests / decodes", options(), PayApi::status);
    // The issue's own table, before anything is compared with it
    assertThat(counts(plain.get("today, 503")))
        .containsExactly("3 / 1", "3 / 1", "3 / 1", "1 / 1", "1 / 1", "3 / 1");
    table(
        "With @OnUndecodable: requests / decodes (fallback calls)",
        tolerantOptions(),
        PayApi::tolerantStatus);
  }

  @Test
  void theOtherMethodsOfOneCopy() {
    RetryOn rule = RetryOn.error(PaymentError.class, PaymentError::isTransient);
    Map<String, PayApi> copies = new LinkedHashMap<>();
    copies.put("A", HkjHttpClients.withRetry(client, rule, policy));
    copies.put(
        "A otherwise 503",
        HkjHttpClients.withRetry(client, rule.otherwise(r -> r.statusValue() == 503), policy));
    copies.put("B", HkjHttpClients.withRetry(client, RetryOn.retryableErrors(), policy));
    copies.forEach(
        (name, api) -> {
          StringBuilder out = new StringBuilder("\n" + name + ", a 503 that is busy:");
          row = ROWS.getFirst();
          out.append(" status ").append(measure(api, PayApi::status));
          out.append(", init (POST) ").append(measure(api, PayApi::init));
          out.append(", narrowStatus ").append(measure(api, PayApi::narrowStatus));
          out.append(", statusLater ");
          requests.set(0);
          decodes.set(0);
          String later = String.valueOf(api.statusLater().unsafeRun());
          out.append(requests).append(" / ").append(decodes).append(' ').append(later);
          row = new Row("ledger", 503, JSON, "{\"success\":false,\"error\":{\"code\":\"L1\"}}");
          out.append(", ledger ").append(measure(api, PayApi::ledger));
          requests.set(0);
          try {
            api.find();
          } catch (RuntimeException e) {
            out.append(", find ")
                .append(requests)
                .append(" / 0 ")
                .append(e.getClass().getSimpleName());
          }
          System.out.println(out);
        });
  }

  @Test
  void retryAfterStillReachesThePolicy() {
    row = ROWS.getFirst();
    retryAfter = "7";
    List<Duration> hints = new CopyOnWriteArrayList<>();
    RetryPolicy reading =
        policy
            .delayFrom(
                failure -> {
                  RetryAfterHint.read(failure).ifPresent(hints::add);
                  return RetryAfterHint.read(failure);
                })
            .withMaxDelay(Duration.ofMillis(1));
    HkjHttpClients.withRetry(
            client, RetryOn.error(PaymentError.class, PaymentError::isTransient), reading)
        .status();
    assertThat(requests).hasValue(3);
    assertThat(hints).containsExactly(Duration.ofSeconds(7), Duration.ofSeconds(7));
  }

  @Test
  void aKeptErrorBelongsToItsCall() throws Exception {
    PayApi api =
        HkjHttpClients.withRetry(
            client, RetryOn.error(PaymentError.class, PaymentError::isTransient), policy);
    row = ROWS.getFirst();
    int calls = 200;
    List<Object> errors = new CopyOnWriteArrayList<>();
    try (var threads = java.util.concurrent.Executors.newFixedThreadPool(8)) {
      for (int i = 0; i < calls; i++) {
        threads.submit(() -> errors.add(System.identityHashCode(api.status().run().getLeft())));
      }
    }
    assertThat(errors).hasSize(calls);
    assertThat(requests).hasValue(3 * calls);
    assertThat(decodes).hasValue(3 * calls);
  }

  @Test
  void anErrorThatBindsJsonOfAnotherShape() {
    row = ROWS.getLast();
    PayApi strict =
        HkjHttpClients.withRetry(
            client, RetryOn.error(LedgerError.class, error -> error.code() != null), policy);
    PayApi withStatus =
        HkjHttpClients.withRetry(
            client,
            RetryOn.<LedgerError>error(LedgerError.class, error -> error.code() != null)
                .otherwise(r -> r.statusValue() == 503),
            policy);
    System.out.println("\nR6 into a plain record, A: " + result(strict));
    System.out.println("R6 into a plain record, A otherwise 503: " + result(withStatus));
  }

  private String result(PayApi api) {
    Cell cell = measure(api, PayApi::ledger);
    return cell + " " + cell.result();
  }
}
