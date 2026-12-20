/**
 * The text of /privacy and /terms. Google's OAuth consent screen links to both
 * (Google Auth Platform → Branding), so they must stay public and stay true.
 *
 * HONESTY (uiux_plan.md §7) applies here more than anywhere: every statement
 * must match what the code does today. Re-check this file when you change what
 * is stored (db/migration), what the browser keeps (localStorage keys), who
 * hosts what, or when email sending is switched on, and bump LEGAL_UPDATED.
 */

/** Shown as "Last updated" on both pages. */
export const LEGAL_UPDATED = '20 December 2026';

/** Where people write for questions and deletion requests. Also the OAuth
 *  consent screen's "User support email", so keep the two the same. */
export const CONTACT_EMAIL = 'boseabhisek76@gmail.com';

export type LegalDocId = 'privacy' | 'terms';

/** A paragraph, or a bulleted list. Text may contain **bold** runs. */
export type LegalBlock = string | { list: string[] };

export interface LegalSection {
  heading: string;
  blocks: LegalBlock[];
}

export interface LegalDoc {
  title: string;
  summary: string;
  sections: LegalSection[];
}

const PRIVACY: LegalDoc = {
  title: 'Privacy policy',
  summary:
    'JobX keeps only what it needs to watch careers pages for you: your Google account ID, your ' +
    'email address, and the companies and preferences you set. No passwords, no ads, no trackers, ' +
    'and we never sell your data.',
  sections: [
    {
      heading: 'Who we are',
      blocks: [
        'JobX ("JobX", "we", "us") is a job-discovery tool. It reads the public careers pages of ' +
          'companies you choose and shows you new roles, scored against the keywords you set. ' +
          'This policy explains what JobX collects, why, and the choices you have.',
      ],
    },
    {
      heading: 'What we collect',
      blocks: [
        '**When you sign in with Google**, Google tells us your Google account ID and your email ' +
          'address. We store those two things. We do not store your name, profile photo or ' +
          'password, and we never see your Google password.',
        '**What you give us while using JobX:**',
        {
          list: [
            'the companies you choose to watch;',
            'your search preferences: keywords, words to exclude, your experience range, and the ' +
              'countries and cities you are interested in;',
            'what you do with each match: saved, applied or dismissed;',
            'the name or link of a company whose careers page we could not read yet, if you ask ' +
              'us to add it.',
          ],
        },
        '**Technical data:** when your account was created and when you last signed out. Our ' +
          'hosting providers keep standard server logs (such as IP address, time and the page ' +
          'requested) to run and protect the service. To stop abuse of sign-in, JobX briefly keeps ' +
          'IP addresses in memory; they are not written to our database.',
        "**Job postings** come from companies' public careers pages. They are not personal data " +
          'about you.',
      ],
    },
    {
      heading: 'How we use it',
      blocks: [
        {
          list: [
            'to sign you in and keep you signed in;',
            'to check the companies you watch and score new roles against your preferences;',
            'to show you your feed, your watchlist and your saved and applied roles;',
            'to decide which careers pages to support next (from add-company requests);',
            'to keep JobX secure and working.',
          ],
        },
        'We do not use your data for advertising, we do not build profiles of you for anyone else, ' +
          'and we do not sell or rent your data.',
        'JobX does not send you email today. If we add email alerts, we will update this policy ' +
          'before we send any.',
      ],
    },
    {
      heading: 'Data from Google',
      blocks: [
        'JobX asks Google only for basic sign-in information (your account ID and email address). ' +
          "JobX's use and transfer of information received from Google APIs will adhere to the " +
          'Google API Services User Data Policy, including the Limited Use requirements.',
      ],
    },
    {
      heading: 'Cookies and browser storage',
      blocks: [
        'JobX uses no cookies of its own, and no analytics, advertising or tracking scripts. It ' +
          "keeps three small items in your browser's local storage:",
        {
          list: [
            '**jobx-session**: your sign-in token, so you stay signed in (it expires after 7 days ' +
              'and is removed when you sign out);',
            '**jobx-theme**: light or dark theme, if you choose one;',
            '**jobx-nav-collapsed**: whether the sidebar is collapsed.',
          ],
        },
        "When you open the sign-in card, your browser loads Google's sign-in script from Google. " +
          "Google's own privacy policy covers what Google does with it.",
      ],
    },
    {
      heading: 'Who we share it with',
      blocks: [
        'Only with the service providers that run JobX for us, and only so they can do that:',
        {
          list: [
            '**Google**: sign-in;',
            '**Vercel**: hosts the JobX website;',
            '**Render**: runs the JobX server;',
            '**Supabase**: hosts the JobX database.',
          ],
        },
        'These providers may process data outside your country. We may also disclose data if the ' +
          'law requires it. We share nothing else.',
        "When you open a job, you go to the employer's own careers page. JobX does not send your " +
          'data to employers and does not apply for you.',
      ],
    },
    {
      heading: 'How long we keep it',
      blocks: [
        'We keep your account data for as long as you have an account. You can stop watching a ' +
          'company, or change your preferences, at any time in the app.',
        `To delete your account, email **${CONTACT_EMAIL}** from the email address you sign in ` +
          'with. We will delete your account, watchlist, preferences and matches within 30 days. ' +
          'Add-company requests are kept, but no longer linked to you.',
      ],
    },
    {
      heading: 'Your choices and rights',
      blocks: [
        'You can ask us for a copy of your data, ask us to correct it, or ask us to delete it, by ' +
          `writing to **${CONTACT_EMAIL}**. You can also remove JobX's access in your Google ` +
          'account settings at any time.',
      ],
    },
    {
      heading: 'Security',
      blocks: [
        'JobX is served over HTTPS, has no passwords to leak, and checks every request against ' +
          'your sign-in token. No system is perfectly secure, but we take reasonable steps to ' +
          'protect your data.',
      ],
    },
    {
      heading: 'Children',
      blocks: [
        'JobX is a job-search tool for adults. It is not meant for anyone under 18, and we do not ' +
          'knowingly collect data from children.',
      ],
    },
    {
      heading: 'Changes to this policy',
      blocks: [
        'If we change this policy, we will update the date at the top. If a change affects how we ' +
          'use data you have already given us, we will tell you in JobX first.',
      ],
    },
    {
      heading: 'Contact',
      blocks: [`Questions about privacy: **${CONTACT_EMAIL}**.`],
    },
  ],
};

const TERMS: LegalDoc = {
  title: 'Terms of service',
  summary:
    'JobX watches public careers pages and shows you new roles. It is free, in beta, and offered ' +
    "as-is. Use it fairly, check every posting on the employer's own site, and you can leave at " +
    'any time.',
  sections: [
    {
      heading: 'Agreeing to these terms',
      blocks: [
        'By signing in to or using JobX, you agree to these terms and to our privacy policy. If ' +
          'you do not agree, please do not use JobX.',
      ],
    },
    {
      heading: 'What JobX does',
      blocks: [
        'JobX checks the public careers pages of companies you choose, shows you their new roles, ' +
          'and scores each role against the keywords and preferences you set.',
        'JobX is not an employer, a recruiter or a job board. It does not apply to jobs for you, ' +
          'and it does not pass your details to employers. Every "Apply" link takes you to the ' +
          "employer's own page.",
      ],
    },
    {
      heading: 'Your account',
      blocks: [
        'You sign in with a Google account. Your JobX account is for you alone. Keep your Google ' +
          'account secure: anyone who can sign in to it can use your JobX account.',
        'You must be 18 or older to use JobX.',
      ],
    },
    {
      heading: 'Using JobX fairly',
      blocks: [
        'Please do not:',
        {
          list: [
            'copy, scrape or resell JobX or its data;',
            'overload JobX, or get around its limits or security;',
            "try to reach other people's accounts or data;",
            'use JobX for anything unlawful.',
          ],
        },
        'We may suspend or close an account that breaks these rules.',
      ],
    },
    {
      heading: 'Job information and scores',
      blocks: [
        "Job postings come from employers' own careers pages. They can be incomplete, out of date " +
          "or withdrawn, and some pages may be missed. Always check a role on the employer's site " +
          'before you rely on it.',
        'Match scores are calculated automatically from your keywords and preferences. They are a ' +
          'guide, not advice, and not a prediction of whether you will get the job.',
      ],
    },
    {
      heading: 'A free beta',
      blocks: [
        'JobX is free and in beta. We may change, add or remove features, or stop the service, at ' +
          'any time. If we ever introduce paid features, we will tell you first, and you will ' +
          'never be charged without agreeing to it.',
        'JobX is provided "as is" and "as available", without warranties of any kind. We do not ' +
          'promise that it will always be available, error-free, or find every role.',
      ],
    },
    {
      heading: 'Other websites',
      blocks: [
        "JobX links to employers' careers pages and to Google. Those sites have their own terms " +
          'and privacy policies, and we are not responsible for them.',
      ],
    },
    {
      heading: 'Limitation of liability',
      blocks: [
        'To the extent the law allows, JobX is not liable for any indirect or consequential loss, ' +
          'or for a missed, delayed or inaccurate job posting, arising from your use of JobX.',
      ],
    },
    {
      heading: 'Leaving JobX',
      blocks: [
        'You can stop using JobX at any time. To have your account deleted, follow the steps in ' +
          'our privacy policy.',
      ],
    },
    {
      heading: 'Changes to these terms',
      blocks: [
        'We may update these terms. We will change the date at the top, and tell you in JobX about ' +
          'any important change. If you keep using JobX after a change, you accept the new terms.',
      ],
    },
    {
      heading: 'Governing law',
      blocks: ['These terms are governed by the laws of India.'],
    },
    {
      heading: 'Contact',
      blocks: [`Questions about these terms: **${CONTACT_EMAIL}**.`],
    },
  ],
};

export const LEGAL_DOCS: Record<LegalDocId, LegalDoc> = { privacy: PRIVACY, terms: TERMS };

/** Splits "a **b** c" into runs for the template, so no HTML is ever bound. */
export function textRuns(text: string): { text: string; bold: boolean }[] {
  return text
    .split(/(\*\*[^*]+\*\*)/)
    .filter((part) => part.length > 0)
    .map((part) =>
      part.startsWith('**') && part.endsWith('**')
        ? { text: part.slice(2, -2), bold: true }
        : { text: part, bold: false },
    );
}
