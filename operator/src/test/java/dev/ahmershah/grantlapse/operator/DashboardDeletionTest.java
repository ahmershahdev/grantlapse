package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import org.junit.jupiter.api.Test;

@EnableKubernetesMockClient
class DashboardDeletionTest {
  KubernetesClient client;
  KubernetesMockServer server;

  @Test
  void hidesCredentialRetrievalWhileDeletionIsPending() {
    String base = "/apis/grantlapse.ahmershah.dev/v1alpha1/namespaces/" + client.getNamespace();
    server
        .expect()
        .get()
        .withPath(base + "/accesspolicies")
        .andReturn(
            200,
            "{\"apiVersion\":\"grantlapse.ahmershah.dev/v1alpha1\",\"kind\":\"AccessPolicyList\",\"items\":[]}")
        .once();
    server
        .expect()
        .get()
        .withPath(base + "/accessrequests")
        .andReturn(
            200,
            """
        {"apiVersion":"grantlapse.ahmershah.dev/v1alpha1","kind":"AccessRequestList","items":[
          {"apiVersion":"grantlapse.ahmershah.dev/v1alpha1","kind":"AccessRequest",
           "metadata":{"name":"deleting","uid":"11111111-1111-1111-1111-111111111111","resourceVersion":"1",
                       "deletionTimestamp":"2026-12-17T00:00:00Z"},
           "spec":{"policyRef":"reports","durationMinutes":2,"reason":"Review","requester":"alice"},
           "status":{"phase":"Active","verifiedRequester":"alice","credentialSecretRef":"credential-deleting"}},
          {"apiVersion":"grantlapse.ahmershah.dev/v1alpha1","kind":"AccessRequest",
           "metadata":{"name":"active","uid":"22222222-2222-2222-2222-222222222222","resourceVersion":"1"},
           "spec":{"policyRef":"reports","durationMinutes":2,"reason":"Review","requester":"alice"},
           "status":{"phase":"Active","verifiedRequester":"alice","credentialSecretRef":"credential-active"}}
        ]}
        """)
        .once();
    var endpoint = new DashboardEndpoint(client, null);
    var requests = endpoint.forActor(new DecisionIdentity.Actor("alice", false)).requests();
    assertEquals(2, requests.size());
    assertEquals("credential-active", requests.getFirst().credentialSecret());
    assertEquals("deleting", requests.getLast().name());
    assertNull(requests.getLast().credentialSecret());
    assertTrue(requests.getLast().actions().isEmpty());
  }
}
