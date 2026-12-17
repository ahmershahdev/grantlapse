import {
  InMemoryWebStorage,
  UserManager,
  WebStorageStateStore,
} from "oidc-client-ts";

export async function openSession(): Promise<UserManager | undefined> {
  const response = await fetch("/dashboard/config", { cache: "no-store" });
  if (!response.ok) return;
  const config: { authority: string; clientId: string } = await response.json();
  return new UserManager({
    authority: config.authority,
    client_id: config.clientId,
    redirect_uri: location.origin + "/dashboard/",
    response_type: "code",
    scope: "openid",
    automaticSilentRenew: false,
    loadUserInfo: false,
    stateStore: new WebStorageStateStore({ store: sessionStorage }),
    userStore: new WebStorageStateStore({ store: new InMemoryWebStorage() }),
  });
}
