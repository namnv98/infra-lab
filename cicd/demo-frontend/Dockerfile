# syntax=docker/dockerfile:1
# test (vitest + tsc + vite build) → nginx không root, cổng 8080
FROM node:22-alpine AS test
WORKDIR /src
COPY package.json package-lock.json ./
# cache npm giữa các build: package.json đổi cũng không phải tải lại toàn bộ thư viện
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund --prefer-offline
COPY . .
RUN npm test && npm run build

FROM nginxinc/nginx-unprivileged:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=test /src/dist /usr/share/nginx/html
EXPOSE 8080
