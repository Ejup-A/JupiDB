import type { Metadata } from 'next';
import { Plus_Jakarta_Sans, JetBrains_Mono } from 'next/font/google';
import './globals.css';

const sans = Plus_Jakarta_Sans({
  subsets: ['latin'],
  weight: ['400', '500', '600', '700'],
  variable: '--font-sans',
  display: 'swap',
});

const mono = JetBrains_Mono({
  subsets: ['latin'],
  weight: ['400', '500', '600'],
  variable: '--font-mono',
  display: 'swap',
});

export const metadata: Metadata = {
  title: 'JupiDB Studio — Relational Database Engine & Management Console',
  description:
    'Independent Java-based relational database engine with custom page storage, B+ tree indexing, WAL crash recovery, ACID transactions, SQL engine, and management studio.',
  openGraph: {
    title: 'JupiDB Studio — Relational Database Engine & Management Console',
    description:
      'Independent Java-based relational database engine with custom page storage, B+ tree indexing, WAL crash recovery, ACID transactions, SQL engine, and management studio.',
    type: 'website',
  },
  twitter: {
    card: 'summary_large_image',
    title: 'JupiDB Studio — Relational Database Engine & Management Console',
    description:
      'Independent Java-based relational database engine with custom page storage, B+ tree indexing, WAL crash recovery, ACID transactions, SQL engine, and management studio.',
  },
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="en" className={`${sans.variable} ${mono.variable} dark`}>
      <body
        suppressHydrationWarning
        className="bg-[#0B0D10] text-slate-100 font-sans antialiased selection:bg-amber-500/30 selection:text-amber-200"
      >
        {children}
      </body>
    </html>
  );
}
