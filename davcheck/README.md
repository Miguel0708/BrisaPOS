# Prueba WebDAV local

Requiere Linux, Bash, Python 3 con pip, OpenSSL y el entorno de compilación del proyecto. Ejecuta desde la raíz de Brisa, con los scripts de esta carpeta en `davcheck/`.

```sh
bash davcheck/run-test.sh ./gradlew testDebugUnitTest --tests ni.brisa.DavIntegrationTest --rerun-tasks
```

La primera vez se instala WsgiDAV 4.3.3 dentro de `davcheck/lib/`. El script genera una CA efímera y un certificado para 127.0.0.1, inicia un servidor HTTPS WebDAV en un puerto local libre, publica su directorio temporal mediante BRISA_DAV_TEST y ejecuta el comando indicado. Al terminar el comando cierra el servidor y borra los datos temporales. La CA solo se habilita para las conexiones de esta prueba. No se usa ninguna cuenta real. Sin esta variable, JUnit omite la prueba de red.

Se comprueban el archivo ausente, la creación exclusiva, la lectura desde otro cliente, la presencia de datos cifrados en disco, la escritura con ETag, la detección de cambios con un ETag obsoleto y el rechazo de contraseña o clave de cifrado incorrectas. Esta prueba local utiliza archivos de tamaños distintos para provocar un cambio de ETag. En producción, el servidor debe cambiar el ETag en cada modificación, incluso si se escribe el mismo número de bytes en el mismo segundo.
