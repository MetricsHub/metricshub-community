# MetricsHub LLM Inference Server Alert Rules for Prometheus

These rules alert on the vLLM servers that the vLLM connector monitors. They use the conditions of the Problems tables of the LLM Inference dashboards. Each rule alerts once per server and model, except Server Not Reporting, which alerts once per server. A server is a host and a port. The rules do not tell apart two servers with the same host name and port on different sites. The rules add up the values of its engines, except KV Cache Use, which takes the fullest engine. KV Cache Use also waits 5 minutes before it fires, while the dashboards show the problem at once.

## Inference Servers

### Server Not Reporting

#### Purpose
Identify inference servers that have stopped sending metrics.

#### What it detects
The server sent metrics during the last hour, but none during the last 5 minutes.

#### When does it fire
- The server sends no metrics for 5 minutes. It alerts once per server, with the last model the server reported. A firing or pending `MetricsHub-Protocol-Down-Critical` alert for the HTTP protocol of the same host and port suppresses it, and so does a `MetricsHub-Connector-Failed-Critical` alert for the vLLM connector of the same host and port. These alerts cover protocol and connector failures.
- While a protocol or connector alert is pending for the server, this alert is cleared, and it fires again if that alert clears without firing.
- The suppression needs a MetricsHub version that publishes the port on `metricshub.host.up` and `metricshub.connector.status`. With an older version, both alerts fire.
- The alert clears about an hour after the last metrics of the server, or as soon as the server sends metrics again.

#### This may indicate
- A vLLM server that was stopped or that crashed
- A server that no longer answers on its `/metrics` page

#### Recommended action

Check that vLLM is running, that `/metrics` responds, and that MetricsHub can collect it.

#### Critical `for: 0m`
```
topk by (host_name, server_port) (1,
  max by (host_name, site, server_port, gen_ai_request_model) (
    max_over_time(timestamp(gen_ai_server_request_running)[1h:1m])
  )
)
unless on (host_name, server_port)
group by (host_name, server_port) (
  present_over_time(gen_ai_server_request_running[5m])
)
unless on (host_name, server_port) ALERTS{alertname="MetricsHub-Protocol-Down-Critical", protocol="http"}
unless on (host_name, server_port) ALERTS{alertname="MetricsHub-Connector-Failed-Critical", connector_id="vLLM"}
```

### Waiting Requests

#### Purpose
Identify inference servers that cannot keep up with the requests they receive.

#### What it detects
The number of requests waiting in the queue of the server.

#### When does it fire
- The queue of the server has not been empty for 5 minutes.

#### This may indicate
- More requests than the server can handle
- A KV cache too small for the length of the requests

#### Recommended action

Check request traffic, KV cache use and preemptions. If demand stays high, spread traffic across servers or add capacity.

#### Warning `for: 5m`
```
sum by (host_name, site, server_port, gen_ai_request_model) (
  gen_ai_server_request_queued
) > 0
```

### KV Cache Use

#### Purpose
Identify inference servers whose KV cache is close to full.

#### What it detects
The KV cache use of the fullest engine of the server.

#### When does it fire
- The KV cache of at least one engine is 90% full or more for 5 minutes.

#### This may indicate
- Long requests or many concurrent requests
- Requests that will soon wait in the queue or be preempted

#### Recommended action

Check for long prompts, long answers or too many simultaneous requests. Reduce request concurrency or token limits if needed.

#### Warning `for: 5m`
```
max by (host_name, site, server_port, gen_ai_request_model) (
  gen_ai_server_kv_cache_utilization_ratio
) >= 0.9
```

### Preemptions

#### Purpose
Identify inference servers that push running requests out of their KV cache.

#### What it detects
The number of preemptions in the last 5 minutes. A preempted request starts over later.

#### When does it fire
- At least one request was preempted in the last 5 minutes.

#### This may indicate
- A full KV cache
- Requests that answer later than they should

#### Recommended action

Check KV cache use and waiting requests. Reduce concurrent requests or token lengths to ease memory pressure.

#### Warning `for: 0m`
```
sum by (host_name, site, server_port, gen_ai_request_model) (
  increase(gen_ai_server_preemptions_total[5m])
) > 0
```

### Refused Requests

#### Purpose
Identify inference servers that turn requests away.

#### What it detects
The number of requests refused in the last 5 minutes because a configured queue limit was reached.

#### When does it fire
- At least one request was refused in the last 5 minutes.
- It needs vLLM 0.32.0 or later. An older server does not count refused requests, so this alert never fires for it.

#### This may indicate
- A queue that reached its limit
- Clients that got an error instead of an answer

#### Recommended action

Check the queue and its configured limit. Spread incoming traffic across servers or add capacity. Raising the queue limit allows longer waits but does not increase processing capacity.

#### Warning `for: 0m`
```
sum by (host_name, site, server_port, gen_ai_request_model) (
  increase(gen_ai_server_errors_total{error_type="admission_rejected"}[5m])
) > 0
```

### Request Errors

#### Purpose
Identify inference servers where requests fail.

#### What it detects
The share of the requests finished in the last 5 minutes that ended with an error.

#### When does it fire
- At least 1% of the requests finished in the last 5 minutes ended with an error.
- A server that finished no request does not alert.

#### This may indicate
- A problem in the vLLM server, reported in its logs
- Clients that got no complete answer

#### Recommended action

Check vLLM logs around the alert time. Look for errors and recent changes to the model or server configuration.

#### Warning `for: 0m`
```
sum by (host_name, site, server_port, gen_ai_request_model) (
  rate(gen_ai_server_operations_total{gen_ai_response_finish_reason="error"}[5m])
)
/
sum by (host_name, site, server_port, gen_ai_request_model) (
  rate(gen_ai_server_operations_total[5m])
)
>= 0.01
```
