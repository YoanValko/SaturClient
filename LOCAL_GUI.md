# Saturn local web GUI

Saturn starts a loopback-only HTTP server for the bundled GUI. The server binds
to `127.0.0.1` on an ephemeral port and serves the GUI from the mod JAR; it does
not listen on the LAN or the public internet.

After the client starts, type `.webgui` in chat to print the URL. Open that URL
in a browser on the same Windows machine.

The API currently exposes module/category listing, module details, safe setting
updates, module toggles, and in-memory GUI preferences. It intentionally does
not implement accounts, session tokens, passwords, proxies, cloud settings,
browser/file dialogs, clipboard access, remote resources, or multiplayer
management.

All Saturn modules are available through this web API, including automated
combat modules. They remain off unless explicitly toggled. The existing Saturn
source still contains its original module implementations; this integration
must not be described as a full safety audit of the client.

The web bundle is restricted to the click GUI, and the server plus HTML include
a Content Security Policy that allows only same-origin resources and requests.
