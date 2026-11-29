"use strict";

const http = require("node:http");
const { WebSocketServer, WebSocket } = require("ws");

const PORT = Number.parseInt(process.env.PORT || "8080", 10);
const PRODUCTION = process.env.NODE_ENV === "production";
const MAX_MESSAGES_PER_SECOND = 20;
const MAX_MESSAGE_BYTES = 1024;
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/;
const rooms = new Map();

function reply(socket, message) {
  if (socket.readyState === WebSocket.OPEN) {
    socket.send(JSON.stringify(message));
  }
}

function closeWithError(socket, code, reason) {
  if (socket.readyState === WebSocket.OPEN) {
    socket.close(code, reason);
  }
}

function validClickMessage(message) {
  if (!message || typeof message !== "object" || Array.isArray(message)) {
    return false;
  }
  if (!Number.isSafeInteger(message.ts) || message.ts < 0) {
    return false;
  }
  if (message.action === "left_click" ||
      message.action === "right_click" ||
      message.action === "middle_click") {
    return Object.keys(message).every((key) => key === "action" || key === "ts");
  }
  if (message.action === "double_click") {
    return (message.button === undefined ||
      ["left", "right", "middle"].includes(message.button)) &&
      Object.keys(message).every((key) =>
        key === "action" || key === "ts" || key === "button");
  }
  return false;
}

function createServer() {
  const server = http.createServer((request, response) => {
    if (request.url === "/health") {
      response.writeHead(200, {
        "content-type": "application/json",
        "cache-control": "no-store",
      });
      response.end(JSON.stringify({ status: "ok" }));
      return;
    }
    response.writeHead(404, { "content-type": "text/plain" });
    response.end("Not found");
  });

  const wss = new WebSocketServer({
    noServer: true,
    maxPayload: MAX_MESSAGE_BYTES,
    perMessageDeflate: false,
  });

  server.on("upgrade", (request, socket, head) => {
    if (request.url !== "/ws") {
      socket.write("HTTP/1.1 404 Not Found\r\n\r\n");
      socket.destroy();
      return;
    }
    const forwardedProto = request.headers["x-forwarded-proto"];
    const isTls = Boolean(request.socket.encrypted) || forwardedProto === "https";
    if (PRODUCTION && !isTls) {
      socket.write("HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n");
      socket.destroy();
      return;
    }
    wss.handleUpgrade(request, socket, head, (webSocket) => {
      wss.emit("connection", webSocket, request);
    });
  });

  wss.on("connection", (socket) => {
    socket.isAlive = true;
    socket.authenticated = false;
    socket.messageTimes = [];
    socket.authTimer = setTimeout(() => {
      if (!socket.authenticated) {
        closeWithError(socket, 4401, "Authentication required");
      }
    }, 5000);

    socket.on("pong", () => {
      socket.isAlive = true;
    });

    socket.on("error", (error) => {
      console.error(`WebSocket connection error: ${error.message}`);
    });

    socket.on("message", (raw, isBinary) => {
      if (isBinary) {
        closeWithError(socket, 4400, "Text messages only");
        return;
      }
      const now = Date.now();
      socket.messageTimes = socket.messageTimes.filter((time) => now - time < 1000);
      socket.messageTimes.push(now);
      if (socket.messageTimes.length > MAX_MESSAGES_PER_SECOND) {
        closeWithError(socket, 4429, "Rate limit exceeded");
        return;
      }

      let message;
      try {
        message = JSON.parse(raw.toString());
      } catch {
        closeWithError(socket, 4400, "Invalid JSON");
        return;
      }

      if (!socket.authenticated) {
        if (!message || message.type !== "auth" ||
            !["phone", "pc"].includes(message.role) ||
            typeof message.token !== "string" ||
            !TOKEN_PATTERN.test(message.token) ||
            Object.keys(message).some((key) =>
              !["type", "role", "token"].includes(key))) {
          closeWithError(socket, 4401, "Invalid credentials");
          return;
        }
        clearTimeout(socket.authTimer);
        const room = rooms.get(message.token) || { phone: null, pc: null };
        if (room[message.role] && room[message.role].readyState === WebSocket.OPEN) {
          closeWithError(socket, 4409, "Role already connected");
          return;
        }
        socket.authenticated = true;
        socket.role = message.role;
        socket.token = message.token;
        socket.room = room;
        room[message.role] = socket;
        rooms.set(message.token, room);
        reply(socket, { type: "authenticated", role: message.role });
        if (message.role === "phone") {
          reply(socket, { type: "pc_status", online: Boolean(room.pc) });
          if (room.pc) {
            reply(room.pc, { type: "phone_status", online: true });
          }
        } else if (room.phone) {
          reply(room.phone, { type: "pc_status", online: true });
          reply(socket, { type: "phone_status", online: true });
        }
        return;
      }

      if (socket.role !== "phone") {
        closeWithError(socket, 4403, "PC clients cannot send commands");
        return;
      }
      if (message && message.type === "ping" &&
          Number.isSafeInteger(message.ts) && message.ts >= 0 &&
          Object.keys(message).every((key) => key === "type" || key === "ts")) {
        reply(socket, { type: "pong", ts: message.ts });
        return;
      }
      if (!validClickMessage(message)) {
        closeWithError(socket, 4400, "Invalid command");
        return;
      }
      if (socket.room.pc) {
        reply(socket.room.pc, message);
      }
    });

    socket.on("close", () => {
      clearTimeout(socket.authTimer);
      if (!socket.authenticated || !socket.room) {
        return;
      }
      const room = socket.room;
      if (room[socket.role] === socket) {
        room[socket.role] = null;
      }
      if (socket.role === "pc" && room.phone) {
        reply(room.phone, { type: "pc_status", online: false });
      }
      if (socket.role === "phone" && room.pc) {
        reply(room.pc, { type: "phone_status", online: false });
      }
      if (!room.phone && !room.pc) {
        rooms.delete(socket.token);
      }
    });
  });

  const heartbeat = setInterval(() => {
    for (const socket of wss.clients) {
      if (socket.readyState !== WebSocket.OPEN) {
        continue;
      }
      if (!socket.isAlive) {
        socket.terminate();
        continue;
      }
      socket.isAlive = false;
      socket.ping();
    }
  }, 30000);

  server.on("close", () => clearInterval(heartbeat));
  return { server, wss };
}

if (require.main === module) {
  const { server } = createServer();
  server.listen(PORT, process.env.HOST || "0.0.0.0", () => {
    console.log(`VolumeMouse relay listening on port ${PORT}`);
  });
}

module.exports = { createServer, validClickMessage };
