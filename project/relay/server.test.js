"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { WebSocket } = require("ws");
const { createServer, validClickMessage } = require("./server");

function nextJson(iterator) {
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => reject(new Error("Timed out waiting for message")), 2000);
    iterator.next().then(({ value }) => {
      clearTimeout(timeout);
      try {
        resolve(JSON.parse(value.toString()));
      } catch (error) {
        reject(error);
      }
    }, (error) => {
      clearTimeout(timeout);
      reject(error);
    });
  });
}

async function connectClient(endpoint, role, token) {
  const socket = new WebSocket(endpoint);
  await new Promise((resolve, reject) => {
    socket.once("open", resolve);
    socket.once("error", reject);
  });
  const messages = socket[Symbol.asyncIterator]();
  socket.send(JSON.stringify({ type: "auth", role, token }));
  const authenticated = await nextJson(messages);
  assert.deepEqual(authenticated, { type: "authenticated", role });
  return { socket, messages };
}

test("accepts supported click commands and rejects malformed commands", () => {
  for (const action of ["left_click", "right_click", "middle_click"]) {
    assert.equal(validClickMessage({ action, ts: 123 }), true);
  }
  assert.equal(validClickMessage({ action: "double_click", button: "right", ts: 123 }), true);
  assert.equal(validClickMessage({ action: "shell", ts: 1 }), false);
  assert.equal(validClickMessage({ action: "double_click", button: "x", ts: 1 }), false);
  assert.equal(validClickMessage({ action: "left_click", ts: "1" }), false);
  assert.equal(validClickMessage({ action: "left_click", ts: 1, extra: true }), false);
});

test("forwards clicks only to the PC paired with that phone", async (t) => {
  const { server, wss } = createServer();
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  t.after(async () => {
    for (const client of wss.clients) client.terminate();
    await new Promise((resolve) => wss.close(resolve));
    await new Promise((resolve) => server.close(resolve));
  });
  const endpoint = `ws://127.0.0.1:${server.address().port}/ws`;
  const healthResponse = await fetch(`http://127.0.0.1:${server.address().port}/health`);
  assert.equal(healthResponse.status, 200);
  assert.deepEqual(await healthResponse.json(), { status: "ok" });
  const firstToken = "A".repeat(43);
  const secondToken = "B".repeat(43);
  const phone = await connectClient(endpoint, "phone", firstToken);
  const pairedPc = await connectClient(endpoint, "pc", firstToken);
  const otherPc = await connectClient(endpoint, "pc", secondToken);
  assert.deepEqual(await nextJson(pairedPc.messages), { type: "phone_status", online: true });

  phone.socket.send(JSON.stringify({ action: "right_click", ts: 123 }));
  assert.deepEqual(await nextJson(pairedPc.messages), { action: "right_click", ts: 123 });

  let leaked = false;
  otherPc.socket.on("message", () => { leaked = true; });
  await new Promise((resolve) => setTimeout(resolve, 50));
  assert.equal(leaked, false);

  phone.socket.close();
  pairedPc.socket.close();
  otherPc.socket.close();
});
