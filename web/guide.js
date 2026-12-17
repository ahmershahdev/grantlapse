export const repository = "https://github.com/ahmershahdev/grantlapse";
export const maintainer = {
  name: "Ahmer Shah",
  website: "https://ahmershah.dev",
  email: "support@ahmershah.dev",
};
export const summary =
  "Request, approve and automatically remove temporary PostgreSQL, MySQL and SQL Server access with GrantLapse, an open-source Kubernetes operator.";
export const resources = [
  [
    "DatabaseServer",
    "Where access lives",
    "Identifies a PostgreSQL, MySQL or SQL Server endpoint. The administrator credential is referenced by the name of a Secret in the same namespace.",
  ],
  [
    "AccessPolicy",
    "Who can ask",
    "Names the requesters, approvers, existing database role and maximum grant duration. A request refers to this policy by name.",
  ],
  [
    "AccessRequest",
    "Why and for how long",
    "Records the policy, duration and reason for one request. Its status tracks the access lifecycle.",
  ],
];
export const lifecycle = [
  [
    "Confirm the request",
    "Submit a policy, duration and reason. Kubernetes stamps the requester. Confirm the request using your own identity.",
  ],
  [
    "Approve the grant",
    "A different approver named in the policy reviews the request. Approval creates a temporary database login and stores its password in an owned Secret.",
  ],
  [
    "End access",
    "At expiry, the operator disconnects sessions and removes the login and Secret. The requester, an approver or a configured administrator can revoke access early.",
  ],
];
export const emergency =
  "For urgent access, set spec.emergency to true and explain the incident. A confirmed request raises a Kubernetes Warning Event. It still needs independent approval.";
export const example = `apiVersion: grantlapse.ahmershah.dev/v1alpha1
kind: AccessRequest
metadata:
  name: quarterly-review
spec:
  policyRef: reporting-reader
  durationMinutes: 60
  reason: Verify the quarterly report`;

export function plainGuide(origin) {
  return `# GrantLapse\n\n> ${summary}\n\n${resources.map(([kind, , body]) => "## " + kind + "\n\n" + body).join("\n\n")}\n\n## Request lifecycle\n\n${lifecycle.map(([title, body]) => title + " ? " + body).join("\n\n")}\n\n${emergency}\n\n## Request example\n\n\`\`\`yaml\n${example}\n\`\`\`\n\nResource guide: ${origin}/guide\nSource: ${repository}\nMaintainer: ${maintainer.name} ? ${maintainer.website}\nContact: ${maintainer.email}\n`;
}
