# Historial de versiones

## 5.0 · Código de versión 16

- Turnos por cajero y dispositivo, ventas en espera, pago mixto, crédito, abonos y saldos por cobrar o pagar. Cambios en comprobantes, devoluciones y arqueo.
- Aviso sonoro de código desconocido, conteo físico, alertas de vencimiento, sugerencias de compra, historial de precios y etiquetas Code 128.
- Panel de ventas y ganancias, comparación con ayer, gráficas, productos destacados, resultados por cajero y actividad por usuario.
- Google Drive incorpora operaciones, control de instalaciones y copias programadas de la hoja. Requiere actualizar la implementación de Apps Script. La URL y la clave se conservan.
- Migración local de esquema 5 a 6. Consulta CONFIGURAR-5.0.txt antes de actualizar.

## 4.4 · Código de versión 15

- Perfiles locales Teléfono + hub y POS H10 con preferencias independientes. Personalizado conserva los ajustes de 4.3.2.
- Estado de lectores USB en Caja, alias y opción de consultar o agregar por lector. Prueba por ID y reconexión por descriptor.
- Protección ajustable frente a la doble lectura de un código entre dispositivos y botón Sumar 1. Selección manual cuando hay coincidencias múltiples.
- Se mantienen el esquema de datos, la plantilla de inventario y el script de Google Drive.

## 4.3.2 · Código de versión 14

- Detección del modelo H10, prueba del lector integrado, teclado y mensajes configurables.
- Edición del diseño de factura para todos los usuarios activos. Posición, visibilidad y márgenes del logo, separación de artículos y subtítulo.
- Controles con contraseña para pausar, reanudar, desconectar, trabajar sin nube o cambiar de hoja. Los botones siguen disponibles con cuentas compartidas.
- La actualización conserva el esquema de Room, los usuarios y el script de Drive.

## 4.3.1 · Código de versión 13

- Detección del servicio interno SUNMI, prueba de impresión y comprobantes en formato de 58 mm.
- Selector de impresión de Android y envío a impresoras ESC/POS de 58 mm vinculadas por Bluetooth clásico.
- El nuevo menú Impresoras y USB conserva los lectores y las impresoras USB de 58 y 80 mm.
- Se mantienen la firma del APK distribuido, la base de datos y el script de Drive de 4.3.

## 4.3 · Código de versión 12

- Las casillas de selección permiten activar varios escáneres HID a la vez sin sustituir el anterior.
- Se conserva la selección de la versión 4.2 y se pueden olvidar lectores desconectados.
- Probar lectores muestra el código y el número de lecturas por dispositivo, sin tocar el carrito ni las existencias.
- Se mantienen el esquema de Room y el script de Google Drive de 4.2.

## 4.2 · Código de versión 11

- Lecturas HID simultáneas, descuentos, nombre opcional y tickets con menos avance y sin códigos de producto.
- Historial de facturas, reimpresión y devoluciones parciales con reintegro de existencias.
- Recepciones por foto o manuales, comparación de precios y actualización del costo.
- Ganancia por producto y período, cortes históricos y salidas por impuestos.
- Transferencia manual con Drive y copias de inventario cifradas. La migración de Room 4 a 5 conserva las ventas anteriores.

## 4.1 · Código de versión 10

- Caja permite cotizar un producto o un carrito completo y pasar al cobro conservando las cantidades.
- La impresión térmica distingue la cotización del comprobante de pago. Incluye los datos del local, detalle por producto y total en C$, con el equivalente en dólares cuando hay una tasa configurada.
- Las cotizaciones no generan ventas, movimientos ni registros en los cierres de caja. Se mantienen los datos y el script de Drive de la versión 4.0.

SHA-256 del APK de prueba distribuido en MediaFire

`eb15c04bce2db363dcdd27ce087981b68b672ce3b46832bf5f66ae02663c459b`

## 4.0 · Código de versión 9

Primera versión registrada en este repositorio.

- Cuentas compartidas con roles de administrador y cajero, inicio sin conexión para usuarios sincronizados y revocación al recibir los cambios.
- Vinculación de nuevas cajas mediante QR o URL y clave del negocio.
- Factura personalizable con logo térmico, teléfono, dirección, mensaje, cantidades, artículos e importes.
- Recuperación de filas de inventario ausentes y validación de precios y existencias en Google Sheets.

### Verificar la descarga

Compara el SHA-256 con el archivo correspondiente. El APK indicado es el distribuido dentro del ZIP de MediaFire.

```text
14966c077537f9d5f60b9cb0933120f2d0487c8bb46534097500e07e489dc086  Brisa-POS-4.0.zip
062a7b2bc53503d20c264adb896b7ded069ddd5362927e91a01092738f9e006b  Brisa-POS-4.0.apk
```
