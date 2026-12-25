/** NanoKernel Mini-App client SDK types (SDD §4.2). Matches nanokernel_bridge.js. */

export interface JsonRpcRequest {
  jsonrpc: '2.0';
  id: string;
  action: string;
  params?: Record<string, unknown>;
}

export interface JsonRpcError {
  code: number;
  message: string;
  data?: unknown;
}

/** Exactly one of `result` / `error` is non-null. */
export interface JsonRpcResponse<T = unknown> {
  jsonrpc: '2.0';
  id: string | null;
  result: T | null;
  error: JsonRpcError | null;
}

/** Built-in targeted events delivered to a single Mini-App via `NanoKernel.on(...)`. */
export type NanoKernelEventName =
  | 'onAppLaunch'
  | 'onAppShow'
  | 'onAppHide'
  | 'onAppTerminate'
  | 'onPermissionsReset';

export interface NanoKernelBridge {
  /**
   * Invokes a native action. Rejects with a JsonRpcError (timeout after 30 s uses code -32603).
   * Scoped actions (camera, location, biometrics, secure storage) work only while the app is in the foreground:
   * on screen, including while the entry page is still loading (before `onAppLaunch`). They reject with -32003
   * once the app is hidden (`onAppHide`) or closing, and when the host left before the entry page finished.
   */
  invoke<T = unknown>(action: string, params?: Record<string, unknown>): Promise<T>;

  /**
   * Subscribes to a native event stream (see {@link NanoKernelEventName}). Returns an unsubscribe function.
   * `onPermissionsReset` fires with `{}` when the host clears this app's cached permission decisions.
   */
  on<T = unknown>(event: NanoKernelEventName | (string & {}), callback: (data: T) => void): () => void;
}

declare global {
  interface Window {
    readonly NanoKernel: NanoKernelBridge;
    __nanokernel_native_dispatch?: {
      postMessage(payloadJson: string): void;
      onmessage?: ((event: { data: string }) => void) | null;
    };
    readonly __nanokernel_js_callback: (responseJson: string) => void;
    readonly __nanokernel_js_event: (eventJson: string) => void;
  }
}
