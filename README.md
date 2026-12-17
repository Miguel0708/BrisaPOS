# Brisa POS 4.1

Sistema de punto de venta e inventario para Android. Permite vender sin internet, cobrar en córdobas y dólares, registrar gastos y cerrar la caja. En Caja, usa **Cotizar** para mostrar o imprimir un presupuesto y **Cobrar** para registrar una venta.

## Cotizar una compra

1. Añade uno o varios productos y ajusta sus cantidades.
2. Pulsa **Cotizar** para revisar el detalle en C$. Si hay una tasa válida, verás también el equivalente en dólares.
3. Conecta una impresora térmica ESC/POS USB de 58 u 80 mm y pulsa **Enviar cotización a impresora**. La cotización utiliza el logo, teléfono y dirección de Ajustes → Factura.
4. Elige **Editar carrito** para cambiar productos o vaciar el carrito. Si el cliente acepta, pulsa **Pasar al cobro**, selecciona el método de pago y confirma la venta.

Las cotizaciones dejan intactos el inventario y los reportes. No reservan productos ni acreditan pagos. La cotización es temporal. Si otra caja cambia los precios o las existencias y ya no alcanza el stock, vuelve a revisar el carrito. El cobro normal sigue disponible directamente en Caja.

## Instalación

[Descargar Brisa POS 4.1](https://github.com/Miguel0708/BrisaPOS/releases/tag/v4.1)

Extrae el ZIP y abre `Brisa-POS-4.1.apk`. Si ya tienes Brisa, realiza una copia de seguridad y elige **Actualizar** sin desinstalar. Sigue la [guía de actualización](LEEME.txt) para activar los usuarios compartidos. Usa el [script de Google Drive](Brisa-Drive.txt) en la hoja original de tu negocio.

- La plantilla con tres ejemplos ficticios se genera durante la compilación en `build/plantilla/Inventario-Brisa.xlsx`. También se incluye en el ZIP de MediaFire.
- [Historial de versiones y verificación del APK](CHANGELOG.md)


Android 8 o posterior. Consulta [LEEME.txt](LEEME.txt) para actualizar desde 3.2, preparar Google Drive, publicar cuentas y personalizar comprobantes. El directorio de usuarios es opcional. La biblioteca incluida ZXing Core 3.5.3 usa licencia Apache 2.0.

## Compilación y pruebas

El proyecto usa Kotlin, Compose, Material 3, Room y los modelos de ML Kit incluidos en el APK. Instala JDK 17 o 21, Android SDK Platform 35 y Build Tools 35.0.0. Configura ANDROID_HOME o abre la carpeta Brisa en Android Studio. La primera compilación descarga dependencias.

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

En Windows sustituye `./gradlew` por `gradlew.bat`. El APK de prueba se genera en `build/outputs/apk/debug/Brisa-debug.apk`. El paquete es `ni.brisa`, con código de versión 10. La compilación de prueba usa la clave local de depuración con depuración de la aplicación desactivada. Una compilación realizada en otro equipo con una clave distinta no puede reemplazar la versión entregada.

Las pruebas cubren la migración, las ventas, las monedas, los roles, el flujo de interfaz, las hojas de cálculo, el análisis de etiquetas, los datos ESC/POS, la lectura HID y la combinación entre bases Room. La integración HTTPS opcional usa el servidor de prueba descrito en **davcheck/README.md**. Para operar en una tienda, verifica primero la cámara, la impresora, el lector, el hub y la cuenta de Google Drive con tus equipos.
