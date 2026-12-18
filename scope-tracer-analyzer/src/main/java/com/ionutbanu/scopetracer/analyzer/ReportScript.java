package com.ionutbanu.scopetracer.analyzer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * The report's one script and the Content-Security-Policy that lets only it run (#277). Kept
 * together, away from the renderer, so the hash is computed from the very string that is embedded.
 */
final class ReportScript {

  private ReportScript() {}

  /**
   * The text of the report's one executable script, exactly as it sits between {@code <script>} and
   * {@code </script>}. The Content-Security-Policy hash is computed from this same string (#277),
   * so the two cannot drift apart.
   */
  static final String FILTER_SCRIPT =
      "\n"
          + """
              (function(){
                var search   = document.getElementById('search');
                var okSuccess  = document.getElementById('show-success');
                var okFailed   = document.getElementById('show-failed');
                var okCancelled = document.getElementById('show-cancelled');
                function update() {
                  var q = search.value.trim().toLowerCase();
                  document.querySelectorAll('section[data-scope]').forEach(function(s) {
                    var nm = s.dataset.scope.toLowerCase();
                    var oc = s.dataset.outcome;
                    var nameOk = !q || nm.indexOf(q) >= 0;
                    var outcomeOk =
                      (oc === 'success'    && okSuccess.checked)   ||
                      (oc === 'failed'     && okFailed.checked)    ||
                      (oc === 'cancelled'  && okCancelled.checked) ||
                      (oc === 'incomplete');
                    s.style.display = (nameOk && outcomeOk) ? '' : 'none';
                  });
                  document.querySelectorAll('details.scope-group').forEach(function(d) {
                    var any = Array.from(d.querySelectorAll('section[data-scope]'))
                      .some(function(s){ return s.style.display !== 'none'; });
                    d.style.display = any ? '' : 'none';
                  });
                }
                search.addEventListener('input', update);
                okSuccess.addEventListener('change', update);
                okFailed.addEventListener('change', update);
                okCancelled.addEventListener('change', update);

                var errorsOnly = document.getElementById('errors-only');
                if (errorsOnly) errorsOnly.addEventListener('click', function() {
                  okSuccess.checked = false;
                  okFailed.checked = true;
                  okCancelled.checked = true;
                  update();
                });

                var exportBtn = document.getElementById('export-json');
                if (exportBtn) exportBtn.addEventListener('click', function() {
                  var data = document.getElementById('trace-data');
                  if (!data) return;
                  var blob = new Blob([data.textContent], {type: 'application/json'});
                  var url = URL.createObjectURL(blob);
                  var a = document.createElement('a');
                  a.href = url;
                  a.download = 'scope-tracer-trace.json';
                  document.body.appendChild(a);
                  a.click();
                  document.body.removeChild(a);
                  URL.revokeObjectURL(url);
                });
              })();
              """;

  /** {@code <meta>} carrying the policy: only the filter script above may run. */
  static final String CSP_META =
      "<meta http-equiv=\"Content-Security-Policy\" content=\"script-src 'sha256-"
          + sha256Base64(FILTER_SCRIPT)
          + "'\"/>\n";

  private static String sha256Base64(String text) {
    try {
      var digest =
          MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
      return Base64.getEncoder().encodeToString(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // SHA-256 is required of every JDK
    }
  }
}
