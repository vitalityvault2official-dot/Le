package com.example

/**
 * Lightweight, zero-tracking JavaScript DOM cleaner injected when
 * Safe / Reader Mode is toggled ON. Removes cookie-consent banners,
 * fixed overlay modals, soft login walls, and ad/redirect scripts,
 * then formats the clean main article content + open media links.
 */
object SafeModeScripts {

    val CLEANER_JS: String = """
        (function() {
          try {
            if (window.__cinderSafeModeApplied) return 'already_applied';
            window.__cinderSafeModeApplied = true;

            // 1. Neutralize common popup/redirect hijacks
            window.open = function() { return null; };
            window.alert = function() {};
            window.confirm = function() { return false; };

            // 2. Remove intrusive cookie banners, CMP overlays, soft login walls & ad frames
            var selectors = [
              '#onetrust-banner-sdk', '#onetrust-consent-sdk', '.onetrust-pc-dark-filter',
              '.qc-cmp2-container', '.fc-consent-root', '.cc-window', '.cc-banner',
              '#cookie-banner', '#cookie-notice', '#gdpr-banner', '#cookieConsent',
              '[id*="cookie-consent"]', '[class*="cookie-banner"]', '[class*="cookie-consent"]',
              '[class*="consent-banner"]', '[class*="consent-modal"]', '[id*="sp_message_container"]',
              '[class*="paywall"]', '[class*="login-wall"]', '[class*="modal-backdrop"]',
              '[class*="newsletter-popup"]', '[class*="interstitial"]',
              'iframe[src*="doubleclick"]', 'iframe[src*="googlesyndication"]',
              'iframe[src*="taboola"]', 'iframe[src*="outbrain"]', 'ins.adsbygoogle'
            ];
            selectors.forEach(function(sel) {
              document.querySelectorAll(sel).forEach(function(el) { el.remove(); });
            });

            // 3. Remove high z-index fixed/sticky overlays blocking viewport & unlock scroll
            var allEls = document.querySelectorAll('div, section, aside');
            var vw = window.innerWidth || 360;
            var vh = window.innerHeight || 640;
            allEls.forEach(function(el) {
              var st = window.getComputedStyle(el);
              if (st.position === 'fixed' || st.position === 'sticky') {
                var rect = el.getBoundingClientRect();
                var z = parseInt(st.zIndex, 10) || 0;
                var coversLargeArea = (rect.width >= vw * 0.7 && rect.height >= vh * 0.35);
                if (z >= 999 || coversLargeArea) {
                  el.remove();
                }
              }
            });
            document.documentElement.style.setProperty('overflow', 'auto', 'important');
            document.body.style.setProperty('overflow', 'auto', 'important');
            document.body.style.setProperty('position', 'static', 'important');

            // 4. Extract clean primary content + media links
            var candidate = document.querySelector('article')
              || document.querySelector('main')
              || document.querySelector('[role="main"]')
              || document.querySelector('.article-body, .post-content, .entry-content, #content');

            if (!candidate) {
              var best = null;
              var bestScore = 0;
              document.querySelectorAll('div, section').forEach(function(el) {
                var txt = (el.innerText || '').trim();
                if (txt.length > 250 && el.children.length < 40) {
                  var score = txt.length - (el.querySelectorAll('a').length * 30);
                  if (score > bestScore) {
                    bestScore = score;
                    best = el;
                  }
                }
              });
              candidate = best || document.body;
            }

            var pageTitle = document.title || location.hostname;
            var clone = candidate.cloneNode(true);
            clone.querySelectorAll('script, style, nav, footer, aside, form, iframe, svg, button, noscript, .ad, .ads, .advertisement, .share, .social').forEach(function(n) {
              n.remove();
            });

            // Collect open downloadable media & document links before replacing DOM
            var mediaLinks = [];
            var seen = {};
            var mediaRe = /\.(pdf|epub|doc|docx|txt|zip|mp4|webm|mkv|mp3|m3u8)(\?|#|$)/i;
            document.querySelectorAll('a[href], video[src], audio[src], source[src]').forEach(function(el) {
              var href = el.href || el.src || el.currentSrc || '';
              if (href && mediaRe.test(href) && !seen[href]) {
                seen[href] = true;
                var label = (el.innerText || href.split('/').pop().split('?')[0] || 'Media').trim().slice(0, 64);
                mediaLinks.push({ url: href, label: label });
              }
            });

            var mediaHtml = '';
            if (mediaLinks.length > 0) {
              mediaHtml = '<div style="margin-top:26px;padding:14px;border-radius:14px;background:#10151C;border:1px solid #1F2A37;">'
                + '<div style="font-family:monospace;font-size:11px;color:#38BDF8;letter-spacing:0.8px;margin-bottom:10px;">OPEN MEDIA &amp; DOCUMENTS (' + mediaLinks.length + ')</div>'
                + mediaLinks.slice(0, 20).map(function(m) {
                    var safeUrl = m.url.replace(/"/g, '&quot;');
                    var safeLbl = m.label.replace(/</g, '&lt;').replace(/>/g, '&gt;');
                    return '<a href="' + safeUrl + '" style="display:block;padding:8px 10px;margin-bottom:6px;border-radius:8px;background:#161D26;color:#22E5A0;font-size:13px;text-decoration:none;word-break:break-all;">' + safeLbl + '</a>';
                  }).join('')
                + '</div>';
            }

            // Build calm dark Reader View shell
            var style = document.createElement('style');
            style.textContent =
              'html,body{margin:0;padding:0;background:#090C10!important;color:#E2E8F0!important;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif!important;line-height:1.68!important;font-size:17px!important;}'
              + '.cinder-reader{max-width:720px;margin:0 auto;padding:18px 18px 64px;}'
              + '.cinder-pill{display:inline-block;font-family:monospace;font-size:10px;letter-spacing:1px;color:#22E5A0;background:#104031;border:1px solid rgba(34,229,160,0.35);padding:4px 9px;border-radius:99px;margin-bottom:10px;}'
              + '.cinder-title{font-size:24px;line-height:1.28;font-weight:700;color:#F8FAFC;margin:0 0 8px 0;}'
              + '.cinder-host{font-family:monospace;font-size:11px;color:#64748B;margin-bottom:20px;padding-bottom:14px;border-bottom:1px solid #1F2A37;word-break:break-all;}'
              + '.cinder-body img{max-width:100%!important;height:auto!important;border-radius:12px;margin:14px 0;}'
              + '.cinder-body video{max-width:100%!important;height:auto!important;border-radius:12px;margin:14px 0;}'
              + '.cinder-body a{color:#38BDF8!important;text-decoration:none;}'
              + '.cinder-body h1,.cinder-body h2,.cinder-body h3{color:#F8FAFC!important;line-height:1.3!important;margin-top:24px!important;}'
              + '.cinder-body p{margin:12px 0!important;color:#CBD5E1!important;}'
              + '.cinder-body pre,.cinder-body code{background:#10151C!important;color:#22E5A0!important;border-radius:6px;padding:2px 5px;overflow-x:auto;}'
              + '.cinder-body blockquote{border-left:3px solid #22E5A0;margin:14px 0;padding:4px 14px;color:#94A3B8;}';

            document.head.innerHTML = '<meta charset="utf-8"/><meta name="viewport" content="width=device-width,initial-scale=1"/>';
            document.head.appendChild(style);

            var escTitle = pageTitle.replace(/</g, '&lt;').replace(/>/g, '&gt;');
            var escHost = location.href.replace(/</g, '&lt;').replace(/>/g, '&gt;');
            document.body.innerHTML =
              '<div class="cinder-reader">'
              + '<div class="cinder-pill">SAFE VIEW • READER MODE</div>'
              + '<h1 class="cinder-title">' + escTitle + '</h1>'
              + '<div class="cinder-host">' + escHost + '</div>'
              + '<div class="cinder-body">' + clone.innerHTML + '</div>'
              + mediaHtml
              + '</div>';
            window.scrollTo(0, 0);
            return 'cleaned';
          } catch (e) {
            return 'error';
          }
        })();
    """.trimIndent()
}
