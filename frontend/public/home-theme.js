// The home page (home.html) starts dark unless the visitor chose light, and offers a switch in the top bar.
// It shares the 'hourforge:theme' choice with the app (public/theme-init.js, src/app/theme.ts).
;(function () {
  var key = 'hourforge:theme'
  var root = document.documentElement
  var saved = null
  try {
    saved = localStorage.getItem(key)
  } catch (error) {
    /* No storage: dark, without remembering. */
  }
  root.dataset.theme = saved === 'light' ? 'light' : 'dark'

  document.addEventListener('DOMContentLoaded', function () {
    var button = document.getElementById('theme')
    if (!button) return
    function label() {
      button.setAttribute('aria-label', root.dataset.theme === 'dark' ? 'Włącz jasny motyw' : 'Włącz ciemny motyw')
    }
    label()
    button.addEventListener('click', function () {
      root.dataset.theme = root.dataset.theme === 'dark' ? 'light' : 'dark'
      try {
        localStorage.setItem(key, root.dataset.theme)
      } catch (error) {
        /* The switch still works for this visit. */
      }
      label()
    })
  })
})()
