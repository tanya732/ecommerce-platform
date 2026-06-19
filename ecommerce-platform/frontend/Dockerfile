# syntax=docker/dockerfile:1

# ----- Stage 1: build the static bundle -----
FROM node:20-alpine AS build
WORKDIR /app

# Install deps against the lockfile-ish manifest first for layer caching.
COPY package.json ./
RUN npm install

COPY . .
# Vite emits a fully static bundle into dist/.
RUN npm run build

# ----- Stage 2: serve with nginx -----
# No Node in production — just a tiny static file server that also reverse-proxies
# /api to the backend Service so the browser sees a single origin (no CORS).
FROM nginx:1.27-alpine AS runtime
COPY --from=build /app/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf
EXPOSE 80
