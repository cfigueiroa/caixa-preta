// ssl-hook.js — captura o TLS em claro do app. A rede do app passa por BoringSSL
// nativo (okhttp em Java nao aparece), entao o corpo do portal so sai em
// SSL_write/SSL_read. Uso: frida -U -p <pid> -l ssl-hook.js  (ou --frida no coleta.sh)
'use strict';
var NAMES = ["SSL_write", "SSL_read", "BIO_write", "BIO_read"];
var seen = {};
function printable(buf, len) {
  var n = Math.min(len, 8192);
  if (n <= 0) return "";
  var u = new Uint8Array(buf.readByteArray(n));
  var out = "";
  for (var i = 0; i < u.length; i++) {
    var c = u[i];
    out += (c >= 32 && c < 127) || c === 10 ? String.fromCharCode(c) : (c >= 128 ? "" : ".");
  }
  return out;
}
Process.enumerateModules().forEach(function (m) {
  NAMES.forEach(function (n) {
    var addr = Module.findExportByName(m.name, n);
    if (!addr) return;
    console.log("[hook] " + m.name + "!" + n);
    Interceptor.attach(addr, {
      onEnter: function (args) { this.buf = args[1]; this.cap = args[2].toInt32(); },
      onLeave: function (ret) {
        var r = ret.toInt32();
        if (r <= 0) return;
        var len = Math.min(r, this.cap || r, 8192);
        var txt = printable(this.buf, len);
        if (txt.length < 4) return;
        var dir = n.indexOf("write") >= 0 ? ">>" : "<<";
        var key = dir + txt.slice(0, 200);
        var now = Date.now();
        if (seen[key] && now - seen[key] < 1500) return;
        seen[key] = now;
        console.log("[SSL" + dir + " " + m.name + "] " + txt.replace(/\n/g, "\\n"));
      },
    });
  });
});
