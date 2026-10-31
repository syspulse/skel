## Run HttpServer in docker with json parsing

```
docker run --rm -p 8300:8300 syspulse/skel-tools 2>/dev/null | jq .data
```


## Run ncat image on Kubernetes

```
kubectl run ncat -n ingest --rm -i --tty --image syspulse/ncat --port=8300
```
