import Link from 'next/link';

export default function NotFound() {
  return (
    <main className="flex min-h-screen flex-col items-center justify-center bg-[#0B0D10] px-6 text-slate-100">
      <div className="max-w-md rounded-xl border border-slate-800 bg-[#12151B] p-8 text-center">
        <p className="font-mono text-xs uppercase tracking-wider text-amber-400">404</p>
        <h1 className="mt-2 text-lg font-semibold text-slate-100">Page Not Found</h1>
        <p className="mt-2 text-xs text-slate-400">
          The requested route does not exist in JupiDB Studio.
        </p>
        <Link
          href="/"
          className="mt-5 inline-flex items-center rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400"
        >
          Return to Studio
        </Link>
      </div>
    </main>
  );
}
