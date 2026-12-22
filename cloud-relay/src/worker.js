const ROOM_PATH = /^\/relay\/v1\/([a-f0-9]{32})\/(camera|viewer)$/;
const MAX_AUTH_LENGTH = 64;

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/health" && request.method === "GET") {
      return new Response("HomeCam relay is ready");
    }

    const match = ROOM_PATH.exec(url.pathname);
    if (!match || request.method !== "GET") {
      return new Response("Not found", { status: 404 });
    }
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("WebSocket upgrade required", { status: 426 });
    }

    const authorization = request.headers.get("Authorization") ?? "";
    if (!/^Bearer [A-Za-z0-9_-]{43}$/.test(authorization) ||
        authorization.length > MAX_AUTH_LENGTH) {
      return new Response("Unauthorized", { status: 401 });
    }

    const room = env.RELAY_ROOMS.idFromName(match[1]);
    return env.RELAY_ROOMS.get(room).fetch(request);
  },
};

export class RelayRoom {
  constructor(ctx) {
    this.ctx = ctx;
  }

  async fetch(request) {
    const url = new URL(request.url);
    const match = ROOM_PATH.exec(url.pathname);
    if (!match) return new Response("Not found", { status: 404 });
    const role = match[2];
    const authorization = request.headers.get("Authorization") ?? "";
    const authHash = await hashHex(authorization);
    const savedAuthHash = await this.ctx.storage.get("authHash");

    if (savedAuthHash === undefined) {
      if (role !== "camera") return new Response("Camera is not registered", { status: 404 });
      await this.ctx.storage.put("authHash", authHash);
    } else if (!constantTimeEqual(savedAuthHash, authHash)) {
      return new Response("Unauthorized", { status: 401 });
    }

    const sockets = this.ctx.getWebSockets(role);
    if (role === "viewer" && sockets.length >= 2) {
      return new Response("Viewer limit reached", { status: 429 });
    }
    if (role === "camera") {
      for (const oldSocket of sockets) {
        oldSocket.close(1012, "Camera reconnected");
      }
    }

    const pair = new WebSocketPair();
    const client = pair[0];
    const server = pair[1];
    server.serializeAttachment({ role });
    this.ctx.acceptWebSocket(server, [role]);

    if (role === "viewer") {
      notify(this.ctx.getWebSockets("camera"), "VIEWER_CONNECTED");
      notify([server], "CAMERA_CONNECTED");
    } else {
      const viewers = this.ctx.getWebSockets("viewer");
      notify(viewers, "CAMERA_CONNECTED");
      if (viewers.length > 0) notify([server], "VIEWER_CONNECTED");
    }

    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage(socket, message) {
    const { role } = socket.deserializeAttachment() ?? {};
    if (role !== "camera" || typeof message === "string") {
      socket.close(1008, "Only the camera can send video frames");
      return;
    }

    const size = message.byteLength;
    if (size > 160 * 1024) {
      socket.close(1009, "Frame too large");
      return;
    }

    for (const viewer of this.ctx.getWebSockets("viewer")) {
      try {
        viewer.send(message);
      } catch {
        viewer.close(1011, "Relay send failed");
      }
    }
  }

  webSocketClose(socket) {
    this.notifyDisconnect(socket);
  }

  webSocketError(socket) {
    this.notifyDisconnect(socket);
  }

  notifyDisconnect(socket) {
    const { role } = socket.deserializeAttachment() ?? {};
    if (role === "camera") {
      notify(this.ctx.getWebSockets("viewer"), "CAMERA_DISCONNECTED");
    } else if (role === "viewer" && this.ctx.getWebSockets("viewer").length === 0) {
      notify(this.ctx.getWebSockets("camera"), "VIEWER_DISCONNECTED");
    }
  }
}

async function hashHex(value) {
  const digest = new Uint8Array(
    await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value))
  );
  return Array.from(digest, (byte) => byte.toString(16).padStart(2, "0")).join("");
}

function constantTimeEqual(left, right) {
  if (typeof left !== "string" || left.length !== right.length) return false;
  let difference = 0;
  for (let i = 0; i < left.length; i++) {
    difference |= left.charCodeAt(i) ^ right.charCodeAt(i);
  }
  return difference === 0;
}

function notify(sockets, message) {
  for (const socket of sockets) {
    try {
      socket.send(message);
    } catch {
      socket.close(1011, "Relay send failed");
    }
  }
}
