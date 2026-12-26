import os

import uvicorn

if __name__ == "__main__":
    os.umask(0o077)
    uvicorn.run("app.main:app", host=os.getenv("ORA_BIND_HOST", "0.0.0.0"), port=8780,
                proxy_headers=True, forwarded_allow_ips=os.getenv("ORA_TRUSTED_PROXIES", ""),
                server_header=False, access_log=False)
