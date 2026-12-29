package com.ionutbanu.scopetracer.analyzer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * A report page's one script and the Content-Security-Policy that lets only it run (#277). Kept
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

  /**
   * The text of the script of {@link RunPage}, embedded and hashed as {@link #FILTER_SCRIPT} is. It
   * shows one run at a time, as the address says, steps through a run, and leads from a task to its
   * row in the exact numbers. It only sets classes, {@code hidden}, {@code open}, ARIA states, the
   * player's line, focus and scroll positions, and never the address: what the page says is all in
   * the markup. A click is neither stopped nor prevented, as the plugin listens for it on the
   * document.
   */
  static final String RUN_SCRIPT =
      "\n"
          + """
              (function(){
                var runs = Array.from(document.querySelectorAll('article.run'));
                var links = Array.from(document.querySelectorAll('nav a'));
                var first = document.querySelector('article[data-first]');
                var shown = null;
                var marked = null;
                var cameFrom = null;
                var fromKey = false;

                // ---- which run is shown, and the address
                function show(run) {
                  shown = run;
                  runs.forEach(function(r) { r.hidden = r !== run; });
                  links.forEach(function(a) {
                    if (a.getAttribute('href') === '#' + run.id) a.setAttribute('aria-current', 'true');
                    else a.removeAttribute('aria-current');
                  });
                }
                function named() {
                  var id = location.hash.slice(1);
                  try { id = decodeURIComponent(id); } catch (e) { return null; }
                  return id ? document.getElementById(id) : null;
                }
                function reveal(el) {
                  for (var d = el.closest('details'); d; d = d.parentElement.closest('details')) d.open = true;
                }
                function route(loading) {
                  var el = named();
                  var before = shown;
                  var run = el ? el.closest('article.run') || shown || first : first;
                  show(run);
                  var headline = run.querySelector('.headline');
                  if (!loading && run !== before) focus(headline);
                  if (el && el !== run) {
                    reveal(el);
                    el.scrollIntoView();
                  } else if (el || !loading) {
                    headline.scrollIntoView({block: 'nearest'});
                    if (headline.getBoundingClientRect().top < 0) headline.scrollIntoView();
                  }
                }
                function focus(el) {
                  el.setAttribute('tabindex', '-1');
                  el.focus({preventScroll: true});
                }

                // ---- the steps of a run; 0 is all of them
                // Scrolls only the box the drawing is in, never the page
                function sideways(pin) {
                  var box = pin.closest('.cause, .clock-scroll');
                  var around = box.getBoundingClientRect();
                  var at = pin.getBoundingClientRect();
                  if (at.left < around.left || at.right > around.right) {
                    box.scrollLeft += (at.left + at.right - around.left - around.right) / 2;
                  }
                }
                function Player(run) {
                  var items = Array.from(run.querySelectorAll('.steps li'));
                  var controls = run.querySelector('.player');
                  var at = 0;
                  function past(el, name) { return at > 0 && Number(el.getAttribute(name)) > at; }
                  function to(step) {
                    at = step;
                    run.querySelectorAll('.cause [data-step]').forEach(function(el) {
                      el.classList.toggle('later', past(el, 'data-step'));
                    });
                    run.querySelectorAll('.cause [data-end-step]').forEach(function(el) {
                      el.classList.toggle('pending', past(el, 'data-end-step'));
                    });
                    run.querySelectorAll('.pin').forEach(function(el) {
                      var current = Number(el.getAttribute('data-step')) === at;
                      el.classList.toggle('current', current);
                      if (current) sideways(el);
                    });
                    items.forEach(function(li, i) {
                      if (i + 1 === at) li.setAttribute('aria-current', 'step');
                      else li.removeAttribute('aria-current');
                    });
                    if (at) reveal(items[at - 1]);
                    if (controls) state();
                  }
                  var all = controls && controls.querySelector('span').textContent;
                  function state() {
                    var off = [at === 1, at === items.length, at === 0];
                    controls.querySelectorAll('button').forEach(function(b, i) {
                      if (off[i]) b.setAttribute('aria-disabled', 'true');
                      else b.removeAttribute('aria-disabled');
                    });
                    controls.querySelector('span').textContent =
                      at ? 'Step ' + at + ' of ' + items.length : all;
                  }
                  if (controls) {
                    var targets = [
                      function() { return at === 0 ? items.length : Math.max(at - 1, 1); },
                      function() { return Math.min(at + 1, items.length); },
                      function() { return 0; }
                    ];
                    controls.querySelectorAll('button').forEach(function(b, i) {
                      b.addEventListener('click', function() { to(targets[i]()); });
                    });
                    state();
                    controls.hidden = false;
                  }
                  this.to = to;
                  this.toItem = function(li) { to(items.indexOf(li) + 1); };
                }
                var players = runs.map(function(run) { return new Player(run); });

                // ---- from a task to its row
                function openRow(from) {
                  var ids = ['data-scope-id', 'data-task-id'].map(function(name) {
                    return '[' + name + '="' + from.getAttribute(name) + '"]';
                  });
                  var row = from.closest('article').querySelector('.exact tr' + ids.join(''));
                  if (!row) return;
                  if (marked) marked.classList.remove('marked');
                  marked = row;
                  cameFrom = from;
                  row.classList.add('marked');
                  reveal(row);
                  focus(row);
                  row.scrollIntoView({block: 'center'});
                }

                document.addEventListener('click', function(e) {
                  if (e.button !== 0 || !(e.target instanceof Element)) return;
                  var run = e.target.closest('article.run');
                  if (!run) return;
                  var selection = window.getSelection();
                  var selecting = selection && !selection.isCollapsed;
                  if (selecting && !fromKey && !e.target.closest('button')) return;
                  var player = players[runs.indexOf(run)];
                  var pin = e.target.closest('.pin');
                  var item = e.target.closest('.steps li');
                  var task = e.target.closest('.box[data-task-id], .row[data-task-id]');
                  if (pin) player.to(Number(pin.getAttribute('data-step')));
                  else if (item) player.toItem(item);
                  else if (task) openRow(task);
                });

                document.addEventListener('keydown', function(e) {
                  if (e.ctrlKey || e.altKey || e.metaKey || !(e.target instanceof Element)) return;
                  if ((e.key === 'Enter' || e.key === ' ')
                      && e.target.matches('.box[data-task-id], .row[data-task-id]')) {
                    e.preventDefault(); // Space would scroll the page
                    fromKey = true;
                    e.target.dispatchEvent(new MouseEvent('click',
                      {bubbles: true, cancelable: true, view: window, button: 0, detail: 0}));
                    fromKey = false;
                  } else if (e.key === 'Escape' && marked && marked.contains(e.target)) {
                    reveal(cameFrom);
                    cameFrom.focus();
                  }
                });

                var exportButton = document.getElementById('export-json');
                exportButton.addEventListener('click', function() {
                  var data = document.getElementById('trace-data').textContent;
                  var url = URL.createObjectURL(new Blob([data], {type: 'application/json'}));
                  var a = document.createElement('a');
                  a.href = url;
                  a.download = 'scope-tracer-trace.json';
                  document.body.appendChild(a);
                  a.click();
                  document.body.removeChild(a);
                  URL.revokeObjectURL(url);
                });
                exportButton.hidden = false;
                document.body.classList.add('scripted');
                window.addEventListener('hashchange', function() { route(false); });
                route(true);
              })();
              """;

  /** {@code <meta>} carrying the policy: only {@code script} may run. */
  static String cspMeta(String script) {
    return "<meta http-equiv=\"Content-Security-Policy\" content=\"script-src 'sha256-"
        + sha256Base64(script)
        + "'\"/>\n";
  }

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
