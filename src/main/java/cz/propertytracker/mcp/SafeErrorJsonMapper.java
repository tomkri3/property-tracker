package cz.propertytracker.mcp;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.spec.McpError;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The SDK's stateless transport answers a malformed request (bad JSON, wrong {@code Accept}, a body
 * that is no JSON-RPC message) by serializing the {@link McpError} <em>exception object</em>: with
 * a Jackson mapper that is its message, cause and 90-odd stack frames. This mapper turns any {@link
 * Throwable} into {@code {"jsonrpc":"2.0","id":null,"error":{"code":c,"message":"<fixed text>"}}},
 * the fixed text depending only on the JSON-RPC code, and delegates everything else.
 */
final class SafeErrorJsonMapper implements McpJsonMapper {

  static final int PARSE_ERROR = -32700;
  static final int INVALID_REQUEST = -32600;
  static final int INVALID_PARAMS = -32602;
  static final int INTERNAL_ERROR = -32603;

  private final McpJsonMapper delegate;

  SafeErrorJsonMapper(McpJsonMapper delegate) {
    this.delegate = delegate;
  }

  /** The fixed message of a JSON-RPC error code. */
  static String message(int code) {
    return switch (code) {
      case PARSE_ERROR -> "Parse error";
      case INVALID_REQUEST -> "Invalid request";
      case -32601 -> "Method not found";
      case INVALID_PARAMS -> "Invalid params";
      default -> "Internal error";
    };
  }

  /** The JSON-RPC error response body for {@code error}; no text of the exception in it. */
  static Map<String, Object> body(Throwable error) {
    int code = INTERNAL_ERROR;
    if (error instanceof McpError mcp
        && mcp.getJsonRpcError() != null
        && mcp.getJsonRpcError().code() != null) {
      code = mcp.getJsonRpcError().code();
    }
    Map<String, Object> inner = new LinkedHashMap<>();
    inner.put("code", code);
    inner.put("message", message(code));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("jsonrpc", "2.0");
    out.put("id", null);
    out.put("error", inner);
    return out;
  }

  @Override
  public String writeValueAsString(Object value) throws IOException {
    return delegate.writeValueAsString(value instanceof Throwable t ? body(t) : value);
  }

  @Override
  public byte[] writeValueAsBytes(Object value) throws IOException {
    return delegate.writeValueAsBytes(value instanceof Throwable t ? body(t) : value);
  }

  @Override
  public <T> T readValue(String content, Class<T> type) throws IOException {
    return delegate.readValue(content, type);
  }

  @Override
  public <T> T readValue(byte[] content, Class<T> type) throws IOException {
    return delegate.readValue(content, type);
  }

  @Override
  public <T> T readValue(String content, TypeRef<T> type) throws IOException {
    return delegate.readValue(content, type);
  }

  @Override
  public <T> T readValue(byte[] content, TypeRef<T> type) throws IOException {
    return delegate.readValue(content, type);
  }

  @Override
  public <T> T convertValue(Object from, Class<T> type) {
    return delegate.convertValue(from, type);
  }

  @Override
  public <T> T convertValue(Object from, TypeRef<T> type) {
    return delegate.convertValue(from, type);
  }
}
