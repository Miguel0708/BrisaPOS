# Brisa POS 5.0

Sistema de punto de venta e inventario para Android. Permite vender sin internet, cobrar en córdobas y dólares, registrar gastos y cerrar la caja. En Caja, usa **Cotizar** para mostrar o imprimir un presupuesto y **Cobrar** para registrar una venta.

## Novedades de 5.0

- Caja incorpora apertura y cierre por cajero, ventas en espera, crédito y pagos mixtos en córdobas.
- Ventas incluye el panel comparativo, las gráficas por periodo, los resultados por cajero y las cuentas con abonos en efectivo.
- Inventario permite contar por escáner, imprimir etiquetas Code 128, registrar vencimientos, consultar precios anteriores y planificar compras.
- En Ajustes puedes revisar la actividad local y gestionar el acceso de los equipos a la nube.

**Si usas Google Drive, actualiza [Brisa-Drive.txt](Brisa-Drive.txt) en la implementación existente**. Conserva la URL y la clave. Sigue [la guía de la versión 5.0](CONFIGURAR-5.0.txt) para activar las copias diarias, autorizar equipos y probar las dos cajas.

## Configurar dos cajas en 5.0

Consulta [la guía de instalación y pruebas](CONFIGURAR-5.0.txt). Desde **Ajustes → Impresoras y USB → Perfil de caja** elige **Teléfono + hub** en el teléfono y **POS H10** en el terminal. Personalizado conserva la configuración de versiones anteriores. Los perfiles y los nombres de los lectores se guardan en el dispositivo. El inventario se comparte mediante la sincronización de Drive.

En el teléfono, nombra los lectores y asigna General, Consultar o Agregar. El filtro predeterminado del perfil Teléfono + hub omite la segunda lectura del mismo código desde un lector diferente en menos de 600 ms al agregar al carrito. Pulsa **Sumar 1** para confirmar una segunda unidad. Si varios productos activos comparten el mismo código, Brisa pide elegir el artículo.

## Lector integrado del POS H10

1. En el POS activa el escáner desde la utilidad de lectura del fabricante. Elige una sola salida. Empieza por teclado con Enter al final del código.
2. En Brisa abre Ajustes → Impresoras y USB → Lector integrado · H10. El modelo H10 activa Teclado por defecto. Si Android usa otro nombre, elige Teclado y pulsa Guardar lector integrado.
3. Pulsa Probar lector integrado y escanea con el botón físico. Verifica que el código conserve los ceros iniciales. Si la utilidad pega texto, toca el campo de prueba antes de escanear y pulsa Comprobar texto si no llega Enter. Termina la prueba para volver a Caja.
4. En Lector de códigos elige Buscar o Agregar en Caja. Si el H10 escribe como teclado en pantalla, toca primero la búsqueda. El lector también sirve para consultar Inventario y para que un administrador registre un producto.
5. Si la utilidad indica salida por mensajes de Android (Broadcast Intent), elige Mensaje. Copia la acción y el nombre del campo del código desde el POS. Si puedes configurar ambos lados, usa ni.brisa.SCAN y barcode. Guarda y repite la prueba. Esos valores son configurables y no son un estándar del fabricante. Solo activa esta opción si confías en las otras aplicaciones del equipo, ya que pueden enviar mensajes mientras Brisa está en primer plano.
6. Si Android lo presenta como USB HID, selecciónalo en Lector de códigos. La detección del modelo no garantiza que incluya un módulo físico o que su servicio permita leerlo. Un modelo que exija un SDK exclusivo puede necesitar una integración adicional.

## Diseño de factura para todos los usuarios

En Ajustes → Factura o desde Editar diseño de factura en un comprobante, el administrador y el cajero pueden personalizar la impresión. Guarda los cambios para aplicarlos a toda esta caja, incluidas las reimpresiones. Las ventas registradas, sus artículos y sus importes no cambian. El diseño no se sincroniza entre dispositivos.
Importa un logo o elige Mostrar logo. Con Subir logo y Bajar logo ajusta el margen superior entre 0 y 12 mm. El mínimo es 0 mm y el mecanismo puede dejar un margen físico. Ajusta alineación, ancho, intensidad y espacio inferior. Puedes ocultarlo sin borrar la imagen. Elige la separación de productos y revisa la vista de 58 u 80 mm. El ancho real se configura en Impresoras y USB.

## Nube de esta caja

Entra como administrador en Ajustes → Nube → Conexión de esta caja. Cada cambio requiere la contraseña del administrador activo en este dispositivo. Si necesitas enviar operaciones pendientes a la hoja anterior, usa Sincronizar ahora y espera la confirmación antes de desconectar. Conserva la URL y la clave de conexión en privado.
- Pausar sincronización detiene inventario, operaciones y actualizaciones de usuarios incluso al reiniciar. Se mantienen los últimos permisos locales. Las desactivaciones remotas no se aplican durante la pausa. Reanudar sincronización recupera el modo automático o manual previo.
- Desconectar nube quita las credenciales de este dispositivo y permite volver a vincularlo. El historial local, los productos y las cuentas con sus roles se conservan aquí. Las demás cajas y la hoja siguen conectadas. En este equipo las cuentas pasan a ser locales.
- Trabajar sin nube realiza la desconexión y, además, bloquea nuevas conexiones hasta que el administrador pulse Habilitar vinculación.
- Cambiar de nube permite introducir otra URL /exec y clave. Elige Existente para el mismo negocio o Nueva para una hoja vacía preparada con Brisa. En Nueva se envían existencias, catálogo e historial de esta caja. No se transfieren las cuentas compartidas ni el historial de otras cajas. Para evitar cruces se rechazan bases de otro negocio. Revisa el resultado antes de conectar las demás cajas y vuelve a configurar Usuarios compartidos en el destino si corresponde.

## Imprimir en un POS Android

1. Coloca el rollo de 58 mm y entra en Ajustes → Impresoras y USB. Verás el fabricante y el modelo del POS. Pulsa Volver a detectar si acabas de activar el servicio.
2. En un POS con servicio SUNMI compatible aparece Interna SUNMI · 58 mm. Elígela si antes usabas USB. Brisa recuerda la selección en ese equipo. El formato usa 32 columnas y admite un logo de hasta 384 puntos. No se envía una orden de corte a la impresora interna.
3. Pulsa Imprimir prueba. Comprueba el logo, el ancho y el avance antes de cobrar. Puedes ajustar el logo y el avance en Ajustes → Factura. Si el equipo se queda sin papel, coloca el rollo, cierra la tapa y pulsa Volver a detectar.
4. Después de cobrar, pulsa Imprimir en el comprobante. Para una venta anterior, abre Ventas → Facturas → Ver y reimprimir. Las cotizaciones y reimpresiones no descuentan existencias. Si se interrumpe el envío revisa el papel antes de reintentar.
5. Si el POS ofrece un servicio de impresión de Android, actívalo en los ajustes del sistema. Elige Imprimir con Android en Brisa, pulsa Imprimir prueba y selecciona en el diálogo del sistema la impresora y el rollo de 58 mm. Si solo aparece Guardar como PDF, el sistema no está ofreciendo la impresora. El formato final depende del controlador.
6. Si el fabricante indica Bluetooth clásico ESC/POS, vincula el equipo en Android y pulsa Ver Bluetooth vinculado. En Android 12 o posterior autoriza Dispositivos cercanos para ver la lista. Elige solo tu impresora de 58 mm. La lista incluye otros equipos vinculados. Esta opción usa SPP, no Bluetooth LE.
7. La detección directa requiere el servicio del fabricante. Si tu POS usa un SDK privado o el banco bloquea aplicaciones externas, consulta al proveedor del terminal. Indica la marca y modelo, sin números de serie ni datos de pago. La impresión de Brisa no procesa pagos bancarios ni sustituye la certificación fiscal.

Brisa 5.0 usa el SDK com.sunmi:printerlibrary:1.0.24 de Maven Central (Apache 2.0). La integración con el servicio interno se prueba con un dispositivo simulado. Verifica el modelo físico antes de operar en caja. La actualización migra la base local al esquema 6 de Room y conserva los datos.

## Dos lectores USB en la versión 4.3

1. Conecta los dos escáneres al hub. Configura cada uno como teclado USB HID con Enter o Tab al final de la lectura.
2. En **Ajustes → Impresoras y USB → Lector de códigos**, toca **Elegir** y marca ambos. Si venías de 4.2, el lector anterior puede estar marcado. La selección se guarda en el teléfono.
3. Pulsa **Probar lectores** y escanea un código con cada uno. Desplázate hacia abajo para revisar el último código y el contador de cada HID. Con dos activos debes ver **2 de 2 con lectura**. La prueba no añade artículos ni modifica existencias.
4. Pulsa **Finalizar prueba**. Elige **Agregar en Caja** para sumar una unidad por lectura o **Buscar** para consultar precios.

Si Android asigna el mismo descriptor a dos dispositivos, se activan en grupo y Brisa separa las lecturas por ID HID. Si muestra un único HID, revisa la alimentación del hub, la conexión OTG, los cables y el modo de cada escáner. La aplicación necesita dos dispositivos de entrada para separar lecturas simultáneas. El modo Automático acepta todos los teclados externos.

La versión 4.3 mantiene el script de Google Drive, la plantilla y la base de datos de 4.2.

## Otras funciones

| Pantalla | Función |
| --- | --- |
| Caja | Busca y aplica descuentos porcentuales a productos o al carrito. El nombre del cliente es opcional. |
| Inventario → Recepción de mercadería | Lee facturas de proveedor con la cámara o la galería, revisa costos y cantidades y confirma la entrada. |
| Ventas → Facturas | Busca por fecha, hora, número, producto o nombre. Reimprime o devuelve unidades en la caja de origen. |
| Ventas → Ganancias | Consulta las ventas netas y los márgenes por período y producto. Los tickets históricos sin costo no se incluyen en la ganancia. |
| Ventas | Consulta clientes y cortes de esta caja. Registra pagos de impuestos. |
| Ajustes → Impresoras y USB | Usa Elegir para marcar ambos lectores HID con Enter o Tab. Activa Agregar en Caja para agregar con cada lectura. |
| Ajustes → Factura | Ajusta el avance de papel antes del corte. Los tickets omiten el SKU. |
| Ajustes → Nube | Sube o baja el inventario de la hoja vinculada. Guarda o combina una copia cifrada del catálogo en una carpeta de Drive desde el selector de Android. |

La [guía de actualización](LEEME.txt) explica cómo actualizar la implementación actual de Apps Script conservando la URL y la clave. El script 4.2 añade la pestaña **Recepciones Brisa 4.2**. Para probar el script con una hoja simulada ejecuta `node drive-test.js` desde la raíz.

Los reembolsos se registran localmente en una transacción junto con el reingreso de mercancía. El movimiento de dinero se realiza por separado. Solo el administrador puede devolver productos, recibir mercadería y consultar reportes. El registro de nombres permanece en el dispositivo.

## Cotizar una compra

1. Añade uno o varios productos y ajusta sus cantidades.
2. Pulsa **Cotizar** para revisar el detalle en C$. Si hay una tasa válida, verás también el equivalente en dólares.
3. Selecciona la impresora configurada en Ajustes → Impresoras y USB y pulsa **Enviar cotización a impresora**. La cotización utiliza el logo, teléfono y dirección de Ajustes → Factura.
4. Elige **Editar carrito** para cambiar productos o vaciar el carrito. Si el cliente acepta, pulsa **Pasar al cobro**, selecciona el método de pago y confirma la venta.

Las cotizaciones dejan intactos el inventario y los reportes. No reservan productos ni acreditan pagos. La cotización es temporal. Si otra caja cambia los precios o las existencias y ya no alcanza el stock, vuelve a revisar el carrito. El cobro normal sigue disponible directamente en Caja.

## Instalación

[Descargar Brisa POS 5.0](https://github.com/Miguel0708/BrisaPOS/releases/tag/v5.0)

Extrae el ZIP y abre `Brisa-POS-5.0.apk`. Si ya tienes Brisa, sincroniza, realiza una copia de seguridad y elige **Actualizar** sin desinstalar. Consulta [CONFIGURAR-5.0.txt](CONFIGURAR-5.0.txt) para los pasos de Google Drive.

- La plantilla con tres ejemplos ficticios se genera durante la compilación en `build/plantilla/Inventario-Brisa.xlsx`. También se incluye en el ZIP de MediaFire.
- [Historial de versiones y verificación del APK](CHANGELOG.md)


Android 8 o posterior. Consulta [LEEME.txt](LEEME.txt) para actualizar desde 3.2, preparar Google Drive, publicar cuentas y personalizar comprobantes. El directorio de usuarios es opcional. La biblioteca incluida ZXing Core 3.5.3 usa licencia Apache 2.0.

## Compilación y pruebas

El proyecto usa Kotlin, Compose, Material 3, Room y los modelos de ML Kit incluidos en el APK. Instala JDK 17 o 21, Android SDK Platform 35 y Build Tools 35.0.0. Configura ANDROID_HOME o abre la carpeta Brisa en Android Studio. La primera compilación descarga dependencias.

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

En Windows sustituye `./gradlew` por `gradlew.bat`. El APK de prueba se genera en `build/outputs/apk/debug/Brisa-debug.apk`. El paquete es `ni.brisa`, con código de versión 16. La compilación de prueba usa la clave local de depuración con depuración de la aplicación desactivada. Una compilación realizada en otro equipo con una clave distinta no puede reemplazar la versión entregada.

Las pruebas cubren la migración, las ventas, las monedas, los roles, el flujo de interfaz, las hojas de cálculo, el análisis de etiquetas, los datos ESC/POS, la lectura HID y la combinación entre bases Room. La integración HTTPS opcional usa el servidor de prueba descrito en **davcheck/README.md**. Para operar en una tienda, verifica primero la cámara, la impresora, el lector, el hub y la cuenta de Google Drive con tus equipos.
