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
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.javaoperatorsdk.operator.RegisteredController;
import io.javaoperatorsdk.operator.RuntimeInfo;
import io.javaoperatorsdk.operator.api.config.ControllerConfiguration;
import io.javaoperatorsdk.operator.health.InformerResourceVersionHealthCheck.StaleInformer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class InformerResourceVersionHealthCheckTest {

  private static final String CONTROLLER = "controller";
  private static final String EVENT_SOURCE = "eventSource";
  private static final String NAMESPACE = "namespace";
  private static final Duration TIMEOUT = Duration.ofMinutes(15);

  private final AtomicLong nanoTime = new AtomicLong();
  private final RuntimeInfo runtimeInfo = mock(RuntimeInfo.class);
  private final InformerWrappingEventSourceHealthIndicator eventSource =
      mock(InformerWrappingEventSourceHealthIndicator.class);
  private final InformerHealthIndicator informer = informer("1");
  private final InformerResourceVersionHealthCheck healthCheck =
      new InformerResourceVersionHealthCheck(runtimeInfo, TIMEOUT, nanoTime::get);

  @BeforeEach
  void setup() {
    var controller = mock(RegisteredController.class);
    var configuration = mock(ControllerConfiguration.class);
    var healthInfo = mock(ControllerHealthInfo.class);
    when(configuration.getName()).thenReturn(CONTROLLER);
    when(controller.getConfiguration()).thenReturn(configuration);
    when(controller.getControllerHealthInfo()).thenReturn(healthInfo);
    when(healthInfo.informerEventSourceHealthIndicators())
        .thenReturn(Map.of(EVENT_SOURCE, eventSource));
    when(eventSource.informerHealthIndicators()).thenReturn(Map.of(NAMESPACE, informer));
    when(runtimeInfo.isStarted()).thenReturn(true);
    when(runtimeInfo.getRegisteredControllers()).thenReturn(Set.of(controller));
  }

  @Test
  void informerIsNotStaleWithinTimeout() {
    assertThat(healthCheck.staleInformers()).isEmpty();

    advance(TIMEOUT);

    assertThat(healthCheck.staleInformers()).isEmpty();
    assertThat(healthCheck.allInformersAreProgressing()).isTrue();
  }

  @Test
  void informerIsStaleIfResourceVersionDoesNotMoveWithinTimeout() {
    healthCheck.staleInformers();

    advance(TIMEOUT.plusSeconds(1));

    assertThat(healthCheck.staleInformers())
        .containsExactly(
            new StaleInformer(CONTROLLER, EVENT_SOURCE, NAMESPACE, "1", TIMEOUT.plusSeconds(1)));
    assertThat(healthCheck.allInformersAreProgressing()).isFalse();
  }

  @Test
  void movingResourceVersionResetsTheTimeout() {
    healthCheck.staleInformers();
    advance(TIMEOUT.plusSeconds(1));
    assertThat(healthCheck.staleInformers()).hasSize(1);

    when(informer.getLastSyncResourceVersion()).thenReturn("2");

    assertThat(healthCheck.staleInformers()).isEmpty();
    advance(TIMEOUT);
    assertThat(healthCheck.staleInformers()).isEmpty();
    advance(Duration.ofSeconds(1));
    assertThat(healthCheck.staleInformers()).hasSize(1);
  }

  @Test
  void doesNotTrackInformerWithoutResourceVersion() {
    when(informer.getLastSyncResourceVersion()).thenReturn(null);
    healthCheck.staleInformers();
    advance(TIMEOUT.plusSeconds(1));
    assertThat(healthCheck.staleInformers()).isEmpty();

    when(informer.getLastSyncResourceVersion()).thenReturn("1");

    assertThat(healthCheck.staleInformers()).isEmpty();
  }

  @Test
  void unhealthyInformerRestartsTracking() {
    healthCheck.staleInformers();
    advance(TIMEOUT.plusSeconds(1));

    when(informer.getStatus()).thenReturn(Status.UNHEALTHY);
    assertThat(healthCheck.staleInformers()).isEmpty();

    when(informer.getStatus()).thenReturn(Status.HEALTHY);
    assertThat(healthCheck.staleInformers()).isEmpty();
  }

  @Test
  void replacedInformerRestartsTracking() {
    healthCheck.staleInformers();
    advance(TIMEOUT.plusSeconds(1));

    var replacement = informer("1");
    when(eventSource.informerHealthIndicators()).thenReturn(Map.of(NAMESPACE, replacement));

    assertThat(healthCheck.staleInformers()).isEmpty();
  }

  @Test
  void noStaleInformersIfOperatorNotStarted() {
    healthCheck.staleInformers();
    advance(TIMEOUT.plusSeconds(1));

    when(runtimeInfo.isStarted()).thenReturn(false);
    assertThat(healthCheck.staleInformers()).isEmpty();

    when(runtimeInfo.isStarted()).thenReturn(true);
    assertThat(healthCheck.staleInformers()).isEmpty();
  }

  @Test
  void rejectsNonPositiveTimeout() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new InformerResourceVersionHealthCheck(runtimeInfo, Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class,
        () -> new InformerResourceVersionHealthCheck(runtimeInfo, null));
  }

  private void advance(Duration duration) {
    nanoTime.addAndGet(duration.toNanos());
  }

  private static InformerHealthIndicator informer(String resourceVersion) {
    var informer = mock(InformerHealthIndicator.class);
    when(informer.getStatus()).thenReturn(Status.HEALTHY);
    when(informer.getLastSyncResourceVersion()).thenReturn(resourceVersion);
    return informer;
  }
}
