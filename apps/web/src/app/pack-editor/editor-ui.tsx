import { cloneElement, useId, type ButtonHTMLAttributes, type ReactElement } from "react";

export const field = "min-h-11 w-full rounded-md border border-foreground/40 bg-background px-3 py-2 text-sm text-foreground focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-current";
export const panel = "min-w-0 rounded-lg border bg-card p-4 sm:p-5";
export const secondary = "text-sm text-muted-foreground";

export function Button({ variant = "default", className = "", ...props }: ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: "default" | "outline" | "secondary" | "ghost";
}) {
  const styles = {
    default: "border-foreground bg-foreground text-background hover:opacity-85",
    outline: "border-foreground/40 bg-background hover:border-foreground",
    secondary: "border-foreground bg-muted font-semibold",
    ghost: "border-transparent underline underline-offset-4 hover:border-foreground/40",
  };
  return <button type="button" className={`min-h-11 rounded-md border px-3 py-2 text-sm font-medium focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-current disabled:opacity-50 ${styles[variant]} ${className}`} {...props} />;
}

export function Field({ label, children }: { label: string; children: ReactElement<{ id?: string }> }) {
  const id = useId();
  return <div className="min-w-0 space-y-1.5 text-sm font-medium">
    <label htmlFor={id} className="block">{label}</label>
    {cloneElement(children, { id })}
  </div>;
}
