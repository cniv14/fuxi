def param_label(n):
    unit=0
    while n>=1000 and unit<4:
        n/=1000
        unit+=1
    if round(n,2)>=1000 and unit<4:
        n/=1000
        unit+=1
    return f'{n:.2f}'.rstrip('0').rstrip('.')+' kmbt'[unit].strip()
