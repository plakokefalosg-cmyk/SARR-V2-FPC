SARR F.P.C - server plugin for Spigot/Paper
Build: upload these files to a GitHub repo (keep the .github folder), open Actions, download the SARR-FPC artifact.
Or run: mvn package
Needs the PacketEvents plugin (packetevents-spigot 2.15.1, from its GitHub releases).
Delete the old plugins/SARR-FPC/config.yml when updating.
Install: put the jar in plugins/, put server-icon.png next to server.properties, restart.
Commands: /suspicious, /raiders, /trust <player>
Note: base tracking only knows blocks placed after install.
