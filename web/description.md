Call a public or private static method on a top-level class or a public instance method on a singleton Spring Bean in a running local application. Reuse JSON inputs, inspect results as a tree and copy redacted exception chains.

### First call

1. Select a full JDK 17 or 21 executable under AnyDoor permissions. Run or debug your local Java app and save the Java source.
2. Right-click inside the method → **Run AnyDoor** (⌘⌥⇧D). Check the application and PID.
3. For `greet(String name)`, enter `{"name":"Ada"}` and press **⌘Enter**. The sample returns `Hello, Ada`. Use `{}` for methods without arguments.

Press **⌘⌥⇧S** to reopen the last method. Closing the dialog does not cancel a running call. Check **最近调用** (Recent calls) and the application console before retrying.

**macOS Apple Silicon** · Trusted local development only. Calls can change data. Review logs before sharing.
