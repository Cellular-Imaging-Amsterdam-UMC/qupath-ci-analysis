"""Stdio MCP adapter for the active local QuPath CI Analysis session."""

import argparse
import json
import socket
import struct
import sys
from pathlib import Path


VERSIONS = ("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")
MAX_FRAME = 2 * 1024 * 1024
NAME = {"type": "string", "description": "A .py filename from the active project's pythonscripts directory."}
REQUEST_ID = {"type": "string", "description": "A request ID returned by QuPath."}
SOURCES = {
    "sources": {"type": "array", "items": {"enum": ["annotations", "detections", "file"]},
                "description": "Omit to use the CI Analysis input settings. Use file by itself."},
    "selected_only": {"type": "boolean", "description": "For live measurements, true limits the run to selected objects."},
}
REVISION = {"type": "string", "description": "Revision from read_script or write_script."}


def tool(name, description, properties=None, required=(), read_only=True):
    return {
        "name": name,
        "description": description,
        "inputSchema": {"type": "object", "properties": properties or {},
                        "required": list(required), "additionalProperties": False},
        "annotations": {"readOnlyHint": read_only, "openWorldHint": False},
    }


TOOLS = [
    tool("get_context", "Read the QuPath CI Analysis script contract and exact columns for the requested measurement sources.", SOURCES),
    tool("list_scripts", "List Python scripts in the active QuPath project's pythonscripts directory."),
    tool("read_script", "Read a project Python script and its revision.", {"name": NAME}, ("name",)),
    tool("write_script", "Save a new or edited Python script in the active QuPath project.",
         {"name": NAME, "source": {"type": "string", "description": "The full Python script."},
          "revision": REVISION},
         ("name", "source"), read_only=False),
    tool("request_run", "Start a saved Python script immediately in the QuPath project while Local MCP is enabled. Supply either a saved script name or the request_id from write_script.",
         {"request_id": REQUEST_ID, "name": NAME, "revision": REVISION, **SOURCES}, read_only=False),
    tool("get_status", "Check whether a script is saved or a run is running, finished, failed, or stopped.",
         {"request_id": REQUEST_ID}, ("request_id",)),
    tool("get_results", "Inspect text output and list the table, plot, and image results of the current MCP run.",
         {"request_id": REQUEST_ID}, ("request_id",)),
    tool("read_result", "Read a table page or view a PNG preview of a plot or image. Use the item number from get_results.",
         {"request_id": REQUEST_ID, "item": {"type": "integer", "minimum": 1},
          "offset": {"type": "integer", "minimum": 0, "description": "Table row offset."},
          "limit": {"type": "integer", "minimum": 1, "maximum": 50, "description": "Number of table rows."}},
         ("request_id", "item")),
]
TOOL_NAMES = {entry["name"] for entry in TOOLS} | {"propose_script"}


class QuPathConnection:
    def __init__(self, descriptor):
        self.descriptor = descriptor
        self.token = None


def receive(connection, size):
    with connection.makefile("rb") as stream:
        header = stream.read(4)
        if len(header) != 4:
            raise OSError("Incomplete response from QuPath.")
        count = struct.unpack(">I", header)[0]
        if not 1 <= count <= size:
            raise OSError("Unexpected response size from QuPath.")
        payload = stream.read(count)
        if len(payload) != count:
            raise OSError("Incomplete response from QuPath.")
    return json.loads(payload)


def request_qupath(session, tool_name, arguments):
    try:
        descriptor = json.loads(session.descriptor.read_text(encoding="utf-8"))
        port = descriptor["port"]
        token = descriptor["token"]
        if descriptor["version"] != 2 or type(port) is not int or not 1 <= port <= 65535 or not isinstance(token, str):
            raise ValueError("Invalid session descriptor.")
    except (OSError, ValueError, KeyError, TypeError):
        return {"error": "Open CI Analysis with a local QuPath project. Use Local MCP to check the session status."}
    if session.token is not None and token != session.token and tool_name != "get_context":
        return {"error": "The QuPath session changed. Call get_context and check the active project before continuing."}
    message = json.dumps({"token": token, "tool": tool_name, "arguments": arguments},
                         ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    if len(message) > MAX_FRAME:
        return {"error": "The request is too large."}
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=3) as connection:
            connection.settimeout(25)
            connection.sendall(struct.pack(">I", len(message)) + message)
            reply = receive(connection, MAX_FRAME)
            if "result" in reply:
                session.token = token
            return reply
    except (OSError, ValueError):
        return {"error": "The local QuPath session is unavailable. Check Local MCP in CI Analysis and try again."}


def dispatch(method, params, session):
    if method == "initialize":
        requested = params.get("protocolVersion")
        return {
            "protocolVersion": requested if requested in VERSIONS else VERSIONS[0],
            "capabilities": {"tools": {}},
            "serverInfo": {"name": "qupath-ci-analysis", "version": "0.5.0"},
            "instructions": (
                "Use get_context for the QuPath CI Analysis script contract and exact column names. "
                "The built-in contract covers QuPath annotation and detection tables. "
                "The CI Segmentation database skill applies to CI Segmentation DuckDB and SQLite exports. "
                "Use read_script for an existing revision, then write_script, request_run, "
                "get_status, get_results, and read_result to save, run, and inspect the output."
            ),
        }
    if method == "ping":
        return {}
    if method == "tools/list":
        return {"tools": TOOLS}
    if method == "tools/call":
        name = params.get("name")
        arguments = params.get("arguments", {})
        if name not in TOOL_NAMES or not isinstance(arguments, dict):
            raise ValueError("Unknown tool or invalid arguments.")
        reply = request_qupath(session, name, arguments)
        if "error" in reply:
            return {"isError": True, "content": [{"type": "text", "text": reply["error"]}]}
        value = reply["result"]
        picture = value.pop("image_data", None) if name == "read_result" else None
        content = [{"type": "text", "text": json.dumps(value, ensure_ascii=False)}]
        if picture is not None:
            content.append({"type": "image", "data": picture, "mimeType": "image/png"})
        return {"content": content}
    raise LookupError("Method not found.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--session", required=True, type=Path)
    session = QuPathConnection(parser.parse_args().session)
    stream = sys.stdin.buffer
    while raw := stream.readline(MAX_FRAME + 1):
        if len(raw) > MAX_FRAME:
            print("An MCP message exceeded the input limit.", file=sys.stderr)
            return
        request_id = None
        try:
            request = json.loads(raw)
            if not isinstance(request, dict) or request.get("jsonrpc") != "2.0" or not isinstance(request.get("method"), str):
                raise TypeError("Invalid request.")
            if "id" not in request:
                continue
            request_id = request["id"]
            params = request.get("params", {})
            if not isinstance(params, dict):
                raise ValueError("Invalid parameters.")
            response = {"result": dispatch(request["method"], params, session)}
        except json.JSONDecodeError:
            response = {"error": {"code": -32700, "message": "Parse error."}}
        except TypeError as error:
            response = {"error": {"code": -32600, "message": str(error)}}
        except LookupError as error:
            response = {"error": {"code": -32601, "message": str(error)}}
        except ValueError as error:
            response = {"error": {"code": -32602, "message": str(error)}}
        payload = json.dumps({"jsonrpc": "2.0", "id": request_id, **response},
                             ensure_ascii=False).encode("utf-8")
        sys.stdout.buffer.write(payload + b"\n")
        sys.stdout.buffer.flush()


if __name__ == "__main__":
    main()
