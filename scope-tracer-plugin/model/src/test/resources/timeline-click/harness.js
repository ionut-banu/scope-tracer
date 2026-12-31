// Runs in headless Chrome inside a real report, after TaskClick.script has been installed and a
// stub window.cefQuery collects what it sends into window.__sent (TimelineClickBrowserTest, #235).
// The report's own script runs too, and answers the same clicks in the page.
// Every scenario dispatches click events at real elements of the report and records what was sent;
// the result is written as JSON into a pre element, #timeline-click-result, for the test to read from
// --dump-dom. Nothing here decides pass or fail: the test does.
// On load, as only then has the page gone to its address.
window.addEventListener('load', function () {
  var out = {};
  // the run that the address opens in a report of many runs; every other report has no address
  var opened = document.querySelector(':target') || document;

  function click(el, init) {
    init = init || {};
    window.__sent.length = 0;
    el.dispatchEvent(
      new MouseEvent('click', {
        bubbles: true,
        cancelable: true,
        button: init.button === undefined ? 0 : init.button,
        detail: init.detail === undefined ? 1 : init.detail,
      })
    );
    return window.__sent.splice(0);
  }

  function pick(selector) {
    var el = opened.querySelector(selector);
    if (!el) throw new Error('the report has nothing matching ' + selector);
    return el;
  }

  // Clicks every element the selector matches, and there must be one
  function clickAll(selector) {
    pick(selector);
    var sent = [];
    opened.querySelectorAll(selector).forEach(function (el) {
      sent = sent.concat(click(el));
    });
    return sent;
  }

  function ids(el) {
    return el.getAttribute('data-scope-id') + ':' + el.getAttribute('data-task-id');
  }

  // A target inside a task row, so that a wrongly matching closest() would send a message.
  function inFirstRow(html) {
    var cell = pick('tr[data-scope-id][data-task-id] td:last-child');
    var holder = document.createElement('span');
    holder.innerHTML = html;
    cell.appendChild(holder);
    return holder.firstElementChild;
  }

  try {
    // set by the last lines of the report's script
    out.ownScriptRan = document.body.classList.contains('scripted');

    // what is sent for the bar of a task on the clock, its box in the diagram, its row in the exact
    // numbers, and the bar of a task in a nested scope
    var bar = pick('.clock .row[data-scope-id][data-task-id]');
    out.bar = { expected: ids(bar), sent: click(bar.querySelector('.bar')) };
    var box = pick('.cause .box[data-scope-id][data-task-id]');
    out.box = { expected: ids(box), sent: click(box.querySelector('rect')) };
    var row = pick('tr[data-scope-id][data-task-id]');
    out.rowCell = { expected: ids(row), sent: click(row.querySelector('td')) };
    out.rowItself = { expected: ids(row), sent: click(row) };
    var root = bar.getAttribute('data-scope-id');
    var nestedBar = opened.querySelector(
      '.clock .row[data-task-id]:not([data-scope-id="' + root + '"])');
    if (nestedBar) {
      out.nestedBar = { expected: ids(nestedBar), sent: click(nestedBar.querySelector('.bar')) };
    }

    // Enter on a box with the focus: the report's script turns it into a click
    box.focus();
    out.enterOnBox = { expected: ids(box), focused: document.activeElement === box };
    window.__sent.length = 0;
    box.dispatchEvent(
      new KeyboardEvent('keydown', { bubbles: true, cancelable: true, key: 'Enter' }));
    out.enterOnBox.sent = window.__sent.splice(0);

    // nothing is sent inside a link, a button, a form control, a summary or a stack trace
    var excluded = {};
    excluded.link = click(inFirstRow('<a href="#x">link</a>'));
    excluded.reportLink = click(pick('a.anchor-link, a[href^="#"]'));
    excluded.button = click(inFirstRow('<button type="button">b</button>'));
    excluded.input = click(inFirstRow('<input>'));
    excluded.label = click(inFirstRow('<label>l</label>'));
    excluded.select = click(inFirstRow('<select><option>o</option></select>'));
    excluded.textarea = click(inFirstRow('<textarea></textarea>'));
    excluded.summary = click(inFirstRow('<details><summary>s</summary></details>').firstElementChild);
    excluded.childOfLink = click(inFirstRow('<a href="#x"><span>deep</span></a>').firstElementChild);
    excluded.playerButtons = clickAll('.player button'); // Back, Next, Show all
    excluded.stepNumbers = clickAll('.steps button');
    excluded.reportSummaries = clickAll('.clock > summary, .exact > summary');
    if (document.querySelector('nav')) excluded.runStrip = clickAll('nav a, nav a *');
    var stack = opened.querySelector('details.stack-trace');
    if (stack) {
      excluded.stackTraceSummary = click(stack.querySelector('summary'));
      excluded.stackTraceBody = click(stack.querySelector('.stack-trace-body') || stack);
      out.stackTraceIsInATaskRow = !!stack.closest('[data-scope-id][data-task-id]');
    }
    out.excluded = excluded;

    // a click that ends a text selection is left to the page; the same click without one is sent.
    // In a closed block nothing can be selected
    pick('details.exact').open = true;
    var cell = pick('tr[data-scope-id][data-task-id] td:nth-child(2)');
    var range = document.createRange();
    range.selectNodeContents(cell);
    var selection = window.getSelection();
    selection.removeAllRanges();
    selection.addRange(range);
    out.selectedText = { selected: !selection.isCollapsed, sent: click(cell) };
    selection.removeAllRanges();
    out.afterSelection = { expected: ids(row), sent: click(cell) };

    // elements without both ids, and clicks that are not the primary button on an element
    var unmarked = {};
    unmarked.clock = click(pick('.clock svg'));
    unmarked.axis = clickAll('.clock .axis, .clock .axis *');
    unmarked.scopeRow = clickAll('.clock .row.scope, .clock .row.scope *');
    unmarked.diagram = click(pick('.cause svg'));
    unmarked.scopeContainer = clickAll('.cause .scope, .cause .scope > rect, .cause .scope > text');
    unmarked.diagramPins = clickAll('.cause .pin, .cause .pin *');
    unmarked.clockPins = clickAll('.clock .pin, .clock .pin *');
    unmarked.steps = clickAll('.steps li, .steps li span, .steps li b');
    unmarked.headline = clickAll('.headline, .headline b');
    unmarked.scopeMeta = clickAll('.scope-meta');
    var onlyScope = document.createElement('div');
    onlyScope.setAttribute('data-scope-id', '1');
    document.body.appendChild(onlyScope);
    unmarked.onlyScopeId = click(onlyScope);
    var onlyTask = document.createElement('div');
    onlyTask.setAttribute('data-task-id', '1');
    document.body.appendChild(onlyTask);
    unmarked.onlyTaskId = click(onlyTask);
    unmarked.document = click(document);
    unmarked.middleButton = click(bar.querySelector('.bar'), { button: 1 });
    out.unmarked = unmarked;

    // a double click is two click events, detail 1 and 2: one message in all
    var first = click(bar.querySelector('.bar'), { detail: 1 });
    var second = click(bar.querySelector('.bar'), { detail: 2 });
    out.doubleClick = { expected: ids(bar), sent: first.concat(second) };

    // what a report of many runs has around the open run
    if (document.getElementById('overview')) {
      out.opened = opened.id;
      opened = document;
      out.overview = {
        barAboveTheRun: clickAll('.open-run, .open-run *'),
        kinds: clickAll('table.kinds, table.kinds *'),
        search: click(pick('#find')),
        findingLinks: clickAll('.finding .runs a'),
        runLinks: clickAll('.all-runs .runs a'),
      };
    }
  } catch (e) {
    out.error = String(e && e.stack ? e.stack : e);
  }

  var pre = document.createElement('pre');
  pre.id = 'timeline-click-result';
  pre.textContent = JSON.stringify(out);
  document.body.appendChild(pre);
});
