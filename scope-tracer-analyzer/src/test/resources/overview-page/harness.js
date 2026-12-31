// Runs in headless Chrome for OverviewPageBrowserTest, as run-page/harness.js does for the run
// view: uses the pages the test wrote, in frames, as a reader would, and writes what it saw as JSON
// into #overview-page-result. The test decides what is right.
(async function () {
  var out = {};
  var frame;
  var win;
  var doc;

  function wait() {
    return new Promise(function (done) { setTimeout(done, 20); });
  }

  async function load(change) {
    var loaded = new Promise(function (done) { frame.onload = done; });
    change();
    await loaded;
    await wait();
    win = frame.contentWindow;
    doc = win.document;
  }

  async function open(address, width) {
    if (frame) frame.remove();
    frame = document.createElement('iframe');
    frame.width = width || 1200;
    frame.height = 700;
    frame.style.border = '0';
    await load(function () {
      frame.src = address;
      document.body.appendChild(frame);
    });
  }

  function all(selector) {
    return Array.from(doc.querySelectorAll(selector));
  }

  function one(selector) {
    var el = doc.querySelector(selector);
    if (!el) throw new Error('nothing matches ' + selector);
    return el;
  }

  function visible(el) {
    return el.checkVisibility(); // false in a closed block
  }

  function name(el) {
    if (el.matches('.headline')) return 'headline ' + el.closest('article').id;
    if (el.matches('a')) return el.getAttribute('href');
    return el === doc.body ? 'none' : el.id || el.textContent;
  }

  // What is shown: the runs, or the overview; and what the bar says
  function look() {
    var bar = one('.open-run');
    return {
      shown: all('#overview, article.run').filter(visible).map(function (e) { return e.id; }).join(),
      hash: win.location.hash,
      bar: visible(bar) ? bar.innerText.replace(/\s+/g, ' ').trim() : '',
      off: all('.open-run [aria-disabled]').map(function (b) { return b.textContent; }).join(),
      focus: name(doc.activeElement),
      top: Math.round(win.scrollY),
      open: all('#overview details[open]').length,
    };
  }

  // Does what changes the address, and waits until the page has answered
  async function go(change) {
    var moved = new Promise(function (done) {
      win.addEventListener('hashchange', done, { once: true });
    });
    change();
    await moved;
    await wait();
  }

  async function press(label) {
    var button = all('.open-run button').find(function (b) { return b.textContent === label; });
    button.focus();
    await go(function () { button.click(); });
  }

  // Opens a run from a link, goes on to the next, and comes back
  async function visit(link) {
    var seen = {};
    link.scrollIntoView({ block: 'center' });
    seen.before = look();
    link.focus({ preventScroll: true });
    await go(function () { link.dispatchEvent(new win.MouseEvent('click', { bubbles: true, cancelable: true })); });
    seen.opened = look();
    seen.barTop = Math.round(one('.open-run').getBoundingClientRect().top);
    await press('Next run');
    seen.next = look();
    await go(function () { win.history.back(); });
    seen.back = look();
    await go(function () { win.history.forward(); });
    seen.forward = look();
    await load(function () { win.location.reload(); });
    seen.reloaded = look();
    await go(function () { one('.open-run a').click(); });
    seen.all = look();
    return seen;
  }

  function search(text) {
    var field = one('#find');
    field.value = text;
    field.dispatchEvent(new win.Event('input'));
    return {
      rows: all('.kinds tbody tr').filter(visible).length,
      kinds: all('.kind-section').filter(visible).map(function (k) { return k.dataset.name; }).join(),
      runs: all('.all-runs[open] li').filter(visible).length,
      open: all('#overview details[open]').length,
      status: one('[role=status]').textContent,
    };
  }

  // The lowest contrast of text in the page that is shown
  function contrast() {
    function channels(colour) { return colour.match(/[\d.]+/g).map(Number); }
    function luminance(c) {
      var l = c.slice(0, 3).map(function (v) {
        v /= 255;
        return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
      });
      return 0.2126 * l[0] + 0.7152 * l[1] + 0.0722 * l[2];
    }
    var least = 100;
    all('#overview *, .open-run *').forEach(function (el) {
      var texts = Array.from(el.childNodes).some(function (n) {
        return n.nodeType === 3 && n.textContent.trim();
      });
      if (!texts || !visible(el) || el.closest('svg')) return;
      var behind = el;
      var on = channels(win.getComputedStyle(behind).backgroundColor);
      while (on[3] === 0) {
        behind = behind.parentElement;
        on = channels(win.getComputedStyle(behind).backgroundColor);
      }
      var a = luminance(channels(win.getComputedStyle(el).color));
      var b = luminance(on);
      least = Math.min(least, (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05));
    });
    return Math.floor(least * 10);
  }

  try {
    // ---- opening a run from each kind of list, and coming back
    await open('page.html');
    out.start = look();
    one('.finding details').open = true;
    out.finding = await visit(one('.finding details a'));
    await open('page.html');
    out.bar = await visit(one('.kind-times a'));
    await open('page.html');
    one('.all-runs').open = true;
    out.allRuns = await visit(one('.all-runs a'));

    // ---- the ends of a list
    await open('page.html#run-1');
    out.byAddress = look();
    one('.open-run button').click();
    out.beforeFirst = look();
    await go(function () { one('.open-run a').click(); });
    out.allByAddress = look();

    // ---- addresses
    out.addresses = {};
    for (var fragment of ['', '#overview', '#kind-2', '#repeated-scopes', '#run-3', '#scope-1',
      '#run-999', '#scope-999', '#nothing', '#%zz']) {
      await open('page.html' + fragment);
      var target = fragment.length > 1 && fragment !== '#%zz' && doc.getElementById(fragment.slice(1));
      var rect = target && target.getBoundingClientRect();
      out.addresses[fragment] = look().shown +
        (target ? (rect.height > 0 && rect.top < win.innerHeight ? ' in view' : ' out of view') : '');
    }
    await open('page.html#run-2');
    await go(function () { win.location.hash = '#scope-1'; });
    out.insideRun = look();
    await open('condensed.html#run-' + NOT_HELD);
    out.notHeld = look();
    await go(function () { one('.all-runs a').click(); });
    out.condensed = look();

    // ---- the parts of the run view
    await open('page.html');
    await go(function () { one('.finding a').click(); });
    var article = all('article.run').find(visible);
    out.players = all('.player:not([hidden])').length;
    article.querySelectorAll('.player button')[1].click();
    out.step = article.querySelector('.player span').textContent;
    article.querySelector('.cause .box[data-task-id]').dispatchEvent(
      new win.MouseEvent('click', { bubbles: true }));
    out.row = doc.activeElement.localName + ' ' + article.querySelectorAll('.marked').length;

    // ---- the search
    await open('page.html');
    out.search = {};
    for (var text of ['', 'BAD', 'good-33', 'zzz', 'good', '  ']) out.search[text] = search(text);
    out.polite = all('[role=status], .open-run .place[aria-live=polite]').length;
    await open('condensed.html');
    out.search['gOOD-333'] = search('gOOD-333');

    // ---- without the script
    await open('plain.html');
    out.plain = look();
    out.plainControls = all('#overview button, #overview input, .open-run button').filter(visible).length;
    await go(function () { one('.finding a').click(); });
    out.plainRun = look();
    await go(function () { one('.open-run a').click(); });
    out.plainBack = look();

    // ---- the order of the tab key, and that what has it shows it
    await open('page.html');
    out.tabs = [];
    all('#overview a, #overview button, #overview input, #overview summary, #overview [tabindex]')
      .filter(visible).forEach(function (el) {
        var kind = el.closest('.kind-times') ? 'bar' : el.closest('.runs') ? 'run' : el.localName;
        if (kind !== out.tabs[out.tabs.length - 1]) out.tabs.push(kind);
      });

    // ---- layout, colours and printing
    out.layout = {};
    for (var theme of ['light', 'dark']) {
      for (var width of [400, 1200]) {
        for (var address of ['wide.html', 'wide.html#run-1', 'page.html', 'page.html#run-1']) {
          await open(address, width);
          doc.documentElement.dataset.theme = theme;
          all('#overview details').forEach(function (d) { d.open = true; });
          var root = doc.documentElement;
          out.layout[theme + ' ' + width + ' ' + address] =
            (root.scrollWidth > root.clientWidth ? 'scrolls' : 'fits') +
            (contrast() >= 45 ? '' : ', contrast ' + contrast() / 10);
        }
      }
    }
    out.printed = {};
    for (var printed of ['', '#run-2']) {
      await open('page.html' + printed);
      Array.from(doc.styleSheets[0].cssRules).forEach(function (rule) {
        if (rule.media && rule.media.mediaText === 'print') rule.media.mediaText = 'all';
      });
      var seen = look();
      out.printed[printed] = seen.shown + (seen.bar ? ' with the bar' : '') +
        (visible(one('.find')) ? ' with the search' : '');
    }
  } catch (e) {
    out.error = String(e && e.stack ? e.stack : e);
  }

  if (frame) frame.remove();
  var pre = document.createElement('pre');
  pre.id = 'overview-page-result';
  pre.textContent = JSON.stringify(out);
  document.body.appendChild(pre);
  // The page has now loaded, which is what Chrome waits for before it writes the DOM
  document.getElementById('hold').removeAttribute('src');
})();
