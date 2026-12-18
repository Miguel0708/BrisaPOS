# Brisa POS 4.3.1

Sistema de punto de venta e inventario para Android. Permite vender sin internet, cobrar en córdobas y dólares, registrar gastos y cerrar la caja. En Caja, usa **Cotizar** para mostrar o imprimir un presupuesto y **Cobrar** para registrar una venta.

## Imprimir en un POS Android

1. Coloca el rollo de 58 mm y entra en Ajustes → Impresoras y USB. Verás el fabricante y el modelo del POS. Pulsa Volver a detectar si acabas de activar el servicio.
2. En un POS con servicio SUNMI compatible aparece Interna SUNMI · 58 mm. Elígela si antes usabas USB. Brisa recuerda la selección en ese equipo. El formato usa 32 columnas y admite un logo de hasta 384 puntos. No se envía una orden de corte a la impresora interna.
3. Pulsa Imprimir prueba. Comprueba el logo, el ancho y el avance antes de cobrar. Puedes ajustar el logo y el avance en Ajustes → Factura. Si el equipo se queda sin papel, coloca el rollo, cierra la tapa y pulsa Volver a detectar.
4. Después de cobrar, pulsa Imprimir en el comprobante. Para una venta anterior, abre Ventas → Facturas → Ver y reimprimir. Las cotizaciones y reimpresiones no descuentan existencias. Si se interrumpe el envío revisa el papel antes de reintentar.
5. Si el POS ofrece un servicio de impresión de Android, actívalo en los ajustes del sistema. Elige Imprimir con Android en Brisa, pulsa Imprimir prueba y selecciona en el diálogo del sistema la impresora y el rollo de 58 mm. Si solo aparece Guardar como PDF, el sistema no está ofreciendo la impresora. El formato final depende del controlador.
6. Si el fabricante indica Bluetooth clásico ESC/POS, vincula el equipo en Android y pulsa Ver Bluetooth vinculado. En Android 12 o posterior autoriza Dispositivos cercanos para ver la lista. Elige solo tu impresora de 58 mm. La lista incluye otros equipos vinculados. Esta opción usa SPP, no Bluetooth LE.
7. La detección directa requiere el servicio del fabricante. Si tu POS usa un SDK privado o el banco bloquea aplicaciones externas, consulta al proveedor del terminal. Indica la marca y modelo, sin números de serie ni datos de pago. La impresión de Brisa no procesa pagos bancarios ni sustituye la certificación fiscal.

La versión 4.3.1 usa el SDK com.sunmi:printerlibrary:1.0.24 de Maven Central (Apache 2.0). La integración con el servicio interno se prueba con un dispositivo simulado. Verifica el modelo físico antes de operar en caja. Desde 4.3 se conserva la configuración de Google Drive y la base de datos local.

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

[Descargar Brisa POS 4.3.1](https://github.com/Miguel0708/BrisaPOS/releases/tag/v4.3.1)

Extrae el ZIP y abre `Brisa-POS-4.3.1.apk`. Si ya tienes Brisa, realiza una copia de seguridad y elige **Actualizar** sin desinstalar. Sigue la [guía de actualización](LEEME.txt) para activar los usuarios compartidos. Usa el [script de Google Drive](Brisa-Drive.txt) en la hoja original de tu negocio.

- La plantilla con tres ejemplos ficticios se genera durante la compilación en `build/plantilla/Inventario-Brisa.xlsx`. También se incluye en el ZIP de MediaFire.
- [Historial de versiones y verificación del APK](CHANGELOG.md)


Android 8 o posterior. Consulta [LEEME.txt](LEEME.txt) para actualizar desde 3.2, preparar Google Drive, publicar cuentas y personalizar comprobantes. El directorio de usuarios es opcional. La biblioteca incluida ZXing Core 3.5.3 usa licencia Apache 2.0.

## Compilación y pruebas

El proyecto usa Kotlin, Compose, Material 3, Room y los modelos de ML Kit incluidos en el APK. Instala JDK 17 o 21, Android SDK Platform 35 y Build Tools 35.0.0. Configura ANDROID_HOME o abre la carpeta Brisa en Android Studio. La primera compilación descarga dependencias.

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

En Windows sustituye `./gradlew` por `gradlew.bat`. El APK de prueba se genera en `build/outputs/apk/debug/Brisa-debug.apk`. El paquete es `ni.brisa`, con código de versión 13. La compilación de prueba usa la clave local de depuración con depuración de la aplicación desactivada. Una compilación realizada en otro equipo con una clave distinta no puede reemplazar la versión entregada.

Las pruebas cubren la migración, las ventas, las monedas, los roles, el flujo de interfaz, las hojas de cálculo, el análisis de etiquetas, los datos ESC/POS, la lectura HID y la combinación entre bases Room. La integración HTTPS opcional usa el servidor de prueba descrito en **davcheck/README.md**. Para operar en una tienda, verifica primero la cámara, la impresora, el lector, el hub y la cuenta de Google Drive con tus equipos.
