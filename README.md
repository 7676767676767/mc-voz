# MC Voz – chat de voz de proximidad para Minecraft Bedrock (Android)

Todo se hace desde el celular, sin PC.

## Qué trae el zip
- Archivos de la app Android (*.kt, AndroidManifest.xml, app.gradle.kts, build.gradle.kts, settings.gradle.kts, gradle.properties)
- Relé de voz (server.js, package.json)
- build.yml (instrucciones de compilación para GitHub)

## Paso 1 – Compilar el APK con GitHub
1. Creá una cuenta en github.com y un repositorio nuevo (Public o Private).
2. Descomprimí el zip en el celular (app «Archivos» de Google).
3. En el repo: Add file > Upload files > elegí TODOS los archivos descomprimidos
   (sin build.yml, ese va aparte) > Commit changes.
4. Add file > Create new file. En el nombre escribí exactamente:
   .github/workflows/build.yml
   Pegá adentro el contenido de build.yml > Commit changes.
5. Pestaña Actions: se compila solo (3–6 min). Cuando esté en verde,
   entrá a la ejecución y bajá «MC-Voz-APK» (es un zip con el APK adentro).
6. Instalá el APK (permití «instalar apps desconocidas»). Pasáselo a tus amigos.

Si falla, abrí la ejecución en Actions, copiá el error y pasámelo.

## Paso 2 – Relé (gratis, una sola vez, lo hace uno solo)
1. Creá cuenta en render.com con tu GitHub.
2. New > Web Service > elegí tu repo.
3. Runtime: Node. Build Command: npm install. Start Command: node server.js.
   Plan: Free.
4. Cuando termine, copiá la URL (ej: mc-voz.onrender.com). Esa va en la app.
   La primera conexión del día puede tardar ~1 min (el plan gratis «duerme»).

## Paso 3 – Usar la app
Todos: gamertag EXACTO como en Minecraft, mismo código de sala, URL del relé.

Anfitrión (dueño del mundo):
1. Marcá «Soy el anfitrión» y tocá Conectar.
2. En Minecraft: Ajustes > General > desactivá «Requerir WebSockets cifrados».
3. En el mundo (trucos activados) escribí: /wsserver localhost:19134
4. Listo: la app dice «Minecraft: conectado ✔».

Amigos: Conectar (sin marcar anfitrión). Usen auriculares.

## Notas
- El anfitrión ejecuta «gamerule sendcommandfeedback false» al conectar
  (para no llenar el chat). Se puede revertir con /gamerule sendcommandfeedback true
- Sin datos de posición se oye a todos a volumen normal.
- Otra dimensión (Nether/End) = no se oyen entre sí.
- El micrófono solo envía cuando hablás (detección de voz).
