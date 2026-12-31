// Runs in headless Chrome inside a real report (OpenRunBrowserTest, #445). The test puts the scripts
// that OpenRun makes into window.__scripts, functions by name, and the steps to take into
// window.__steps; this takes them one after the other, and after each writes down what the page then
// shows. The result is written as JSON into #timeline-click-result. Nothing here decides pass or fail.
window.addEventListener('load', function () {
  function visible(el) {
    return !!el && el.getClientRects().length > 0;
  }

  function inView(el) {
    if (!visible(el)) return false;
    var at = el.getBoundingClientRect();
    return at.top >= 0 && at.bottom <= window.innerHeight;
  }

  function state() {
    var shown = Array.from(document.querySelectorAll('article.run')).filter(visible);
    return {
      hash: location.hash,
      runs: shown.map(function (run) { return run.id; }),
      headlineInView: shown.length === 1 && inView(shown[0].querySelector('.headline')),
      overview: visible(document.getElementById('overview')),
      barInView: inView(document.querySelector('.open-run')),
      entries: history.length,
      sent: window.__sent.splice(0),
    };
  }

  function take(step) {
    var at = step.indexOf(':');
    var name = at < 0 ? step : step.slice(0, at);
    var value = step.slice(at + 1);
    if (name === 'script') window.__scripts[value]();
    else if (name === 'remove') document.getElementById(value).remove();
    else if (name === 'scrollAway') window.scrollTo(0, document.documentElement.scrollHeight);
    else if (name === 'click') document.querySelector(value).click();
    else if (name === 'address') location.hash = value;
    else throw new Error('no step ' + step);
  }

  var states = [state()];
  var steps = window.__steps.slice();
  function next() {
    if (!steps.length) return finish({ states: states });
    try {
      take(steps.shift());
    } catch (e) {
      return finish({ error: String(e && e.stack ? e.stack : e) });
    }
    // hashchange, and going back, come later
    setTimeout(function () {
      states.push(state());
      next();
    }, 100);
  }

  function finish(result) {
    var pre = document.createElement('pre');
    pre.id = 'timeline-click-result';
    pre.textContent = JSON.stringify(result);
    document.body.appendChild(pre);
  }
  next();
});
