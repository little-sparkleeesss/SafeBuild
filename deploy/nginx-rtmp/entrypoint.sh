#!/bin/sh
set -eu
mkdir -p /tmp/hls /tmp/client_temp /tmp/proxy_temp /tmp/fastcgi_temp /tmp/uwsgi_temp /tmp/scgi_temp
: "${INTERNAL_API_TOKEN:?INTERNAL_API_TOKEN is required}"
RESOLVER=""
while read -r key value rest; do
  if [ "$key" = "nameserver" ]; then
    RESOLVER="$value"
    break
  fi
done < /etc/resolv.conf
: "${RESOLVER:=127.0.0.11}"
ESCAPED=$(printf '%s' "$INTERNAL_API_TOKEN" | sed 's/[&|\\]/\\&/g')
sed -e "s|__INTERNAL_API_TOKEN__|${ESCAPED}|g" -e "s|__DNS_RESOLVER__|${RESOLVER}|g" \
  /etc/nginx/nginx.conf.template > /etc/nginx/nginx.conf
exec /usr/sbin/nginx -c /etc/nginx/nginx.conf -g "daemon off;"
