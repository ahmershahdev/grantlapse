"""One isolated user for the disposable Docker/Kubernetes integration demo."""
import json
import os
import sys
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen

call = json.load(sys.stdin)
headers = {"Origin": call.get("origin", "https://grantlapse.demo.test")}
if call.get("authenticated", True):
    headers["Authorization"] = "Bearer " + Path("/fixture/token").read_text().strip()
body = call.get("body")
if body is not None:
    headers["Content-Type"] = "application/json"
request = Request(os.environ["DEMO_URL"] + call["path"], data=json.dumps(body).encode() if body is not None else None,
                  headers=headers, method=call.get("method", "GET"))
try:
    response = urlopen(request, timeout=25)
except HTTPError as error:
    response = error
with response:
    content = response.read().decode()
    print(json.dumps({"status": response.status, "cache": response.headers.get("Cache-Control"), "body": content}))
