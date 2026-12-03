import { cloneElement, useId, type ButtonHTMLAttributes, type ReactElement } from "react";

export const field =
  "min-h-10 w-full rounded-sm border border-foreground/40 bg-background px-2.5 py-1.5 text-sm text-foreground focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-current";
export const panel = "min-w-0 rounded-sm border bg-card p-3.5 sm:p-4";
export const secondary = "text-xs text-muted-foreground";

export function Button({
  variant = "default",
  size = "md",
  className = "",
  ...props
}: ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: "default" | "outline" | "secondary" | "ghost";
  size?: "sm" | "md";
}) {
  const styles = {
    default: "border-foreground bg-foreground text-background hover:opacity-85",
    outline: "border-foreground/40 bg-background text-foreground hover:border-foreground hover:bg-muted",
    secondary: "border-foreground bg-muted font-semibold text-foreground",
    ghost: "border-transparent text-foreground underline underline-offset-4 hover:border-foreground/40",
  };
  const sizes = {
    sm: "min-h-8 px-2.5 py-1 text-xs",
    md: "min-h-10 px-3 py-1.5 text-sm",
  };
  return (
    <button
      type="button"
      className={`inline-flex items-center justify-center rounded-sm border font-medium focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-current disabled:cursor-not-allowed disabled:opacity-45 ${sizes[size]} ${styles[variant]} ${className}`}
      {...props}
    />
  );
}

export function Field({
  label,
  hint,
  children,
}: {
  label: string;
  hint?: string;
  children: ReactElement<{ id?: string }>;
}) {
  const id = useId();
  return (
    <div className="min-w-0 space-y-1 text-xs font-medium">
      <label htmlFor={id} className="block text-foreground">
        {label}
      </label>
      {cloneElement(children, { id })}
      {hint && <p className="font-normal text-muted-foreground">{hint}</p>}
    </div>
  );
}
