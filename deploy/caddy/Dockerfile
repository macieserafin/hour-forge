FROM caddy:2.11-builder-alpine@sha256:86e132d1d6db8850352b2dbc15f82a4cb25363ac305ee41e11405873e5931f37 AS build
# The upstream image for this Caddy release still includes an older x/net.
RUN xcaddy build v2.11.9 --output /usr/bin/caddy \
    --replace golang.org/x/net=golang.org/x/net@v0.62.0

FROM caddy:2.11-alpine@sha256:003a97808e781aa9f7e75cc2f43d34d461099031faf5e20faefb9f61126836f0
RUN apk upgrade --no-cache
COPY --from=build /usr/bin/caddy /usr/bin/caddy
