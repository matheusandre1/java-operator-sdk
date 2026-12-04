/*
 * Copyright Java Operator SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.javaoperatorsdk.operator.health;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import io.javaoperatorsdk.operator.RuntimeInfo;

/**
 * Detects informers that are running and synced, but whose {@link
 * InformerHealthIndicator#getLastSyncResourceVersion() last synced resource version} has not moved
 * for longer than a timeout. Such an informer holds a watch that no longer delivers events or
 * bookmarks, while its {@link InformerHealthIndicator#getStatus() status} still reports healthy.
 *
 * <p>The check is stateful: every call to {@link #staleInformers()} compares the current resource
 * versions with the ones seen by the previous calls, so it has to be called periodically, typically
 * from a liveness probe. An informer is first tracked by the call that sees it, thus it can be
 * reported as stale at the earliest one timeout after that call.
 *
 * <p>The watch of an informer is re-established at most every 10 minutes, and the API server sends
 * a bookmark before it closes the watch, so the timeout should be longer than that. See {@link
 * #DEFAULT_TIMEOUT}.
 *
 * @since 5.8.0
 */
public class InformerResourceVersionHealthCheck {

  public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(15);

  private final RuntimeInfo runtimeInfo;
  private final long timeoutNanos;
  private final LongSupplier nanoTime;
  private Map<InformerKey, Observation> observations = new HashMap<>();

  public InformerResourceVersionHealthCheck(RuntimeInfo runtimeInfo) {
    this(runtimeInfo, DEFAULT_TIMEOUT);
  }

  public InformerResourceVersionHealthCheck(RuntimeInfo runtimeInfo, Duration timeout) {
    this(runtimeInfo, timeout, System::nanoTime);
  }

  InformerResourceVersionHealthCheck(
      RuntimeInfo runtimeInfo, Duration timeout, LongSupplier nanoTime) {
    if (timeout == null || timeout.isZero() || timeout.isNegative()) {
      throw new IllegalArgumentException("Timeout must be positive, but was: " + timeout);
    }
    this.runtimeInfo = runtimeInfo;
    this.timeoutNanos = timeout.toNanos();
    this.nanoTime = nanoTime;
  }

  /**
   * @return {@code true} if no informer is stale, see {@link #staleInformers()}
   */
  public boolean allInformersAreProgressing() {
    return staleInformers().isEmpty();
  }

  /**
   * Records the current resource version of every informer of the registered controllers and
   * returns the informers whose resource version has not changed for longer than the timeout.
   * Informers that are not running, not synced or have no resource version yet are not tracked,
   * since those are covered by {@link RuntimeInfo#allEventSourcesAreHealthy()}. Returns an empty
   * list if the operator is not started.
   *
   * @return the stale informers, empty if there is none
   */
  @SuppressWarnings("unchecked")
  public synchronized List<StaleInformer> staleInformers() {
    if (!runtimeInfo.isStarted()) {
      observations = new HashMap<>();
      return List.of();
    }
    long now = nanoTime.getAsLong();
    var current = new HashMap<InformerKey, Observation>();
    var stale = new ArrayList<StaleInformer>();
    for (var controller : runtimeInfo.getRegisteredControllers()) {
      var controllerName = controller.getConfiguration().getName();
      var eventSources = controller.getControllerHealthInfo().informerEventSourceHealthIndicators();
      eventSources.forEach(
          (eventSourceName, eventSource) -> {
            Map<String, InformerHealthIndicator> informers = eventSource.informerHealthIndicators();
            informers.forEach(
                (namespace, informer) -> {
                  var resourceVersion = informer.getLastSyncResourceVersion();
                  if (resourceVersion == null || informer.getStatus() != Status.HEALTHY) {
                    return;
                  }
                  var key = new InformerKey(controllerName, eventSourceName, namespace);
                  var previous = observations.get(key);
                  if (previous == null
                      || previous.informer() != informer
                      || !previous.resourceVersion().equals(resourceVersion)) {
                    current.put(key, new Observation(informer, resourceVersion, now));
                    return;
                  }
                  current.put(key, previous);
                  long unchangedNanos = now - previous.sinceNanos();
                  if (unchangedNanos > timeoutNanos) {
                    stale.add(
                        new StaleInformer(
                            controllerName,
                            eventSourceName,
                            namespace,
                            resourceVersion,
                            Duration.ofNanos(unchangedNanos)));
                  }
                });
          });
    }
    observations = current;
    return List.copyOf(stale);
  }

  /**
   * An informer whose resource version did not move within the timeout.
   *
   * @param controllerName name of the controller the informer belongs to
   * @param eventSourceName name of the event source wrapping the informer
   * @param namespace the namespace identifier of the informer, as in {@link
   *     InformerWrappingEventSourceHealthIndicator#informerHealthIndicators()}
   * @param lastSyncResourceVersion the resource version the informer is stuck on
   * @param unchangedFor how long the resource version has been observed unchanged
   */
  public record StaleInformer(
      String controllerName,
      String eventSourceName,
      String namespace,
      String lastSyncResourceVersion,
      Duration unchangedFor) {}

  private record InformerKey(String controllerName, String eventSourceName, String namespace) {}

  private record Observation(
      InformerHealthIndicator informer, String resourceVersion, long sinceNanos) {}
}
