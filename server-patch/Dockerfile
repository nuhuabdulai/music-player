FROM node:22-alpine

WORKDIR /app

# Install yt-dlp and ffmpeg (required for music search/extraction)
RUN apk add --no-cache yt-dlp ffmpeg python3 py3-pip

# yt-dlp binary that lives in ./bin (faster path used by server.js)
RUN mkdir -p /app/bin

# Copy package files first for layer caching
COPY package.json package-lock.json* ./
RUN npm ci --only=production 2>/dev/null || npm install --only=production

# Copy server code
COPY server.js .ai-secret ./

# Runtime user
USER node

EXPOSE 3847

CMD ["node", "server.js"]
