#!/bin/sh
set -eu
RESOLVER=""
while read -r key value rest; do
  if [ "$key" = "nameserver" ]; then
    RESOLVER="$value"
    break
  fi
done < /etc/resolv.conf
: "${RESOLVER:=127.0.0.11}"
sed "s|__DNS_RESOLVER__|${RESOLVER}|g" /etc/nginx/nginx.conf.template > /tmp/nginx.conf
exec /usr/sbin/nginx -c /tmp/nginx.conf -g "daemon off;"
