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
package io.javaoperatorsdk.operator.sample.operations;

import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;

import io.javaoperatorsdk.operator.Operator;
import io.javaoperatorsdk.operator.health.InformerResourceVersionHealthCheck;

import static io.javaoperatorsdk.operator.sample.operations.HealthHandler.sendMessage;

/**
 * Liveness endpoint that fails if an informer has stopped receiving events and bookmarks, so the
 * operator gets restarted. The check is stateful, so a single instance is called periodically by
 * the liveness probe.
 */
public class LivenessHandler extends Handler.Abstract {

  private final InformerResourceVersionHealthCheck informerHealthCheck;

  public LivenessHandler(Operator operator) {
    this.informerHealthCheck = new InformerResourceVersionHealthCheck(operator.getRuntimeInfo());
  }

  @Override
  public boolean handle(Request request, Response response, Callback callback) {
    var staleInformers = informerHealthCheck.staleInformers();
    if (staleInformers.isEmpty()) {
      sendMessage(response, 200, "alive", callback);
    } else {
      sendMessage(response, 503, "stale informers: " + staleInformers, callback);
    }
    return true;
  }
}
